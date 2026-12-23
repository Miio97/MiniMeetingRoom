'use strict';

// Only the admin WebView embeds this module. Camera frames never enter the draft.
let adminKind, adminPage, adminItem, adminOffset = 0, adminQuery = 0, adminTimer;
const adminRows = new Map();
function adminHidden(item) {
  const row = adminRows.get(item.id);
  return row && !row.visible;
}
function previewSample() {
  const sample = el('sampleImage'), label = el('sampleTitle');
  const image = adminItem && adminItem.src;
  sample.hidden = !image;
  if (image) {
    sample.src = image;
    sample.classList.toggle('wide', adminKind === 'BACKGROUND');
  } else sample.removeAttribute('src');
  label.hidden = !!image;
  label.textContent = adminKind === 'FILTER' && adminItem
    ? 'Thử “' + adminItem.name + '” với camera'
    : 'Chọn mẫu để xem trước';
}
function adminSelection(item) {
  adminItem = item;
  previewSample();
  const row = item && adminRows.get(item.id);
  const index = row ? adminPage.items.indexOf(row) : -1;
  el('manage').hidden = !item;
  el('visible').checked = !row || row.visible;
  el('deleteDraft').hidden = !row;
  el('replaceSticker').hidden = !item || adminKind !== 'STICKER';
  el('up').disabled = !row || !!el('query').value.trim() || adminOffset + index === 0;
  el('down').disabled = !row || !!el('query').value.trim() ||
    (!adminPage.more && index === adminPage.items.length - 1);
  el('save').disabled = !item;
  if (item && adminKind === 'BACKGROUND') el('sceneName').value = item.name;
}
async function adminFetch(offset, selectId) {
  clearTimeout(adminTimer);
  const index = ++adminQuery, kind = adminKind, current = () => index === adminQuery;
  const search = el('query').value.trim();
  el('contents').disabled = true;
  el('save').disabled = true;
  el('manage').hidden = true;
  el('prev').disabled = el('next').disabled = true;
  say('Đang tải danh mục hệ thống…');
  try {
    const page = await effectRequest('page', {kind, search, offset});
    if (!current()) return;
    if (!page.items.length && offset > 0) return adminFetch(0);
    const images = new Map(), items = [];
    for (const row of page.items) {
      if (!current()) return;
      items.push(await materialize(kind, row, current, images));
    }
    if (!current()) return;
    imageCache = images;
    adminPage = page;
    adminOffset = offset;
    adminRows.clear();
    items.forEach((item, i) => adminRows.set(item.id, page.items[i]));
    library = {stickers:[], filters:[], scenes:[], auto:false};
    manual = scene = photo = activeFilter = null;
    presets = [];
    const selected = items.find(s => adminRows.get(s.id).id === selectId) || null;
    if (kind === 'STICKER') {
      library.stickers = items;
      selectSticker(selected);
    } else if (kind === 'FILTER') {
      library.filters = items;
      setupFilters([]);
      chooseFilter(selected);
    } else {
      library.scenes = items;
      await selectScene(selected);
    }
    if (!current()) return;
    el('contents').disabled = false;
    el('prev').disabled = !offset;
    el('next').disabled = !page.more;
    el('page').textContent = 'Trang ' + (1 + offset / 8);
    say(items.length ? 'Chọn một mẫu để chỉnh sửa hoặc thêm mẫu mới.'
      : search ? 'Không tìm thấy mẫu phù hợp.' : 'Danh mục trống. Thêm mẫu đầu tiên để bắt đầu.');
    queuePreview();
  } catch (error) {
    if (current()) say('Không tải được danh mục. Bấm Tải lại để thử lại.');
  }
}
function draftOptions(item) {
  if (adminKind === 'STICKER') return {anchor:item.anchor, trigger:item.trigger, scale:item.scale};
  if (adminKind === 'FILTER') {
    const {id, name, version, ...options} = item;
    return options;
  }
  const {color, ink, text, zoom, size, x, y, tx, ty} = item;
  return {color, ink, text, zoom, size, x:Math.round(x), y:Math.round(y),
    tx:Math.round(tx), ty:Math.round(ty)};
}
async function adminChange(op) {
  if (!adminItem || !adminPage || el('contents').disabled) return;
  const item = adminItem, row = adminRows.get(item.id);
  const body = {kind:adminKind, op, revision:adminPage.revision, id:row ? row.id : ''};
  if (op === 'SAVE') {
    body.name = item.name.trim();
    if (!body.name || body.name.length > 45) throw new Error('Tên mẫu cần từ 1 đến 45 ký tự.');
    body.options = draftOptions(item);
    body.visible = el('visible').checked;
    const image = adminKind === 'STICKER' ? item.src : item.photo;
    if (adminKind === 'BACKGROUND') body.clearPhoto = !item.photo;
    if (image && (!row || image !== imageCache.get(row.hash)) && (!row || !row.options.art || item.replaced)) {
      const data = image.slice(image.indexOf(',') + 1);
      const step = Math.floor(adminPage.chunkBytes / 3) * 4;
      if (!step) throw new Error('Máy chủ chưa hỗ trợ tải ảnh.');
      let upload = '';
      for (let i = 0; i < data.length; i += step) {
        say('Tải ảnh lên · ' + Math.floor(i * 100 / data.length) + '%');
        await paceEffects();
        const result = await effectRequest('chunk', {upload, offset:i / 4 * 3, data:data.slice(i, i + step)});
        upload = result.upload;
      }
      body.upload = upload;
      body.length = data.length / 4 * 3 - (data.endsWith('==') ? 2 : data.endsWith('=') ? 1 : 0);
    }
  }
  const result = await effectRequest('change', body);
  if (result.cancelled) return;
  if (!row) el('query').value = '';
  const nextOffset = op === 'UP' && adminPage.items[0] === row ? adminOffset - 8
    : op === 'DOWN' && adminPage.items[7] === row ? adminOffset + 8 : adminOffset;
  await adminFetch(row ? nextOffset : 0, result.id);
  if (!el('contents').disabled) say('Đã lưu bản nháp. Bấm Đồng bộ trên thanh quản trị để phát hành.');
}
async function startAdmin() {
  document.body.classList.add('system-editor');
  document.querySelector('header small').textContent = 'KHÁM PHÁ · QUẢN TRỊ';
  document.querySelector('h1').textContent = 'Hiệu ứng hệ thống';
  const actions = document.createElement('div');
  actions.className = 'tools';
  actions.append(el('apply'), el('save'));
  document.querySelector('header').append(actions);
  el('nativePreview').insertAdjacentHTML('afterbegin',
    '<div class="sample"><img id="sampleImage" alt="Xem trước mẫu" hidden><span id="sampleTitle">Chọn mẫu để xem trước</span></div>');
  document.querySelector('aside h2').textContent = 'Xem trước';
  document.querySelector('#stickers h2').textContent = 'Sticker hệ thống';
  document.querySelector('#stickers p').textContent = 'Chọn ảnh PNG hoặc JPEG tối đa 4 MiB. PNG giữ được nền trong suốt.';
  document.querySelector('#scenes h2').textContent = 'Phông nền hệ thống';
  document.querySelector('#filters p').textContent = 'Chọn một mẫu để chỉnh thông số hoặc tạo filter mới.';
  document.querySelector('aside p').textContent = 'Chỉ mở camera khi bạn bấm thử. Hình ảnh camera được xử lý trên máy này.';
  document.querySelector('aside').insertAdjacentHTML('beforeend',
    '<h2>Phát hành cho mọi người</h2><p>Lưu bản nháp từng mẫu. Bấm Đồng bộ trên thanh quản trị để gửi tất cả thay đổi đã lưu đến Desktop và Web. Chỉ những mẫu đang hiện mới được phát hành.</p>');
  el('trigger').querySelector('option[value="custom"]').remove();
  el('auto').checked = false;
  el('auto').parentElement.hidden = el('auto').parentElement.nextElementSibling.hidden = true;
  for (const id of ['remove','removeScene','deleteFilter','guide']) el(id).hidden = true;
  document.querySelector('footer').hidden = true;
  el('save').textContent = 'Lưu bản nháp';
  el('designer').insertAdjacentHTML('afterbegin','<label>Tên phông<input id="sceneName" maxlength="45"></label>');
  el('sceneName').oninput = () => { if (scene) { scene.name = el('sceneName').value; flatten(); } };
  const section = document.querySelector('section');
  const contents = document.createElement('fieldset');
  contents.id = 'contents';
  for (const id of ['stickers','filters','scenes']) contents.append(el(id));
  section.insertAdjacentHTML('beforeend',
    '<div class="tools"><input type="search" id="query" maxlength="45" placeholder="Tìm theo tên" aria-label="Tìm theo tên"><button id="reload">Tải lại</button></div>');
  section.append(contents);
  section.insertAdjacentHTML('beforeend',
    '<div id="manage" class="tools" hidden><label><input id="visible" type="checkbox">Hiển thị</label>' +
    '<button id="replaceSticker">Đổi ảnh</button><button id="up" title="Đưa lên">↑</button><button id="down" title="Đưa xuống">↓</button>' +
    '<button id="deleteDraft" class="danger">Xóa mẫu</button></div>' +
    '<div class="tools"><button id="prev">Trước</button><span id="page"></span><button id="next">Sau</button></div>');
  choose('replaceSticker', async ([file]) => {
    const target = manual;
    target.src = await importImage(file, 512, true);
    target.replaced = true;
    selectSticker(target);
  });
  el('query').oninput = () => {
    clearTimeout(adminTimer);
    adminQuery++;
    el('contents').disabled = el('save').disabled = true;
    adminTimer = setTimeout(() => adminFetch(0), 280);
  };
  el('prev').onclick = () => adminFetch(adminOffset - 8);
  el('next').onclick = () => adminFetch(adminOffset + 8);
  el('reload').onclick = () => adminFetch(adminOffset);
  el('up').onclick = run(() => adminChange('UP'));
  el('down').onclick = run(() => adminChange('DOWN'));
  el('deleteDraft').onclick = run(() => adminChange('DELETE'));
  el('save').onclick = run(() => adminChange('SAVE'));
  for (const [i, title] of ['Sticker', 'Filter', 'Scene'].entries()) {
    el('tab' + title).onclick = () => {
      if (busy) return;
      tab(title);
      adminKind = effectKinds[i];
      el('query').value = '';
      adminFetch(0);
    };
  }
  adminKind = 'STICKER';
  await adminFetch(0);
  el('apply').disabled = false;
}
