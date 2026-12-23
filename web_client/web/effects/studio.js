'use strict';
const el = id => document.getElementById(id);
const say = message => { el('status').textContent = message; };
const labels = {
  '': 'Chỉ thủ công', Closed_Fist: 'Nắm tay', Open_Palm: 'Xòe bàn tay',
  Pointing_Up: 'Chỉ tay lên', Thumb_Down: 'Ngón cái xuống', Thumb_Up: 'Ngón cái lên',
  Victory: 'Chữ V', ILoveYou: 'I love you', custom: 'Tư thế từ ảnh cá nhân',
  Face_WinkLeft:'Nháy mắt trái', Face_WinkRight:'Nháy mắt phải', Face_Smile:'Cười',
  Face_Smirk:'Cười lệch miệng', Face_Open:'Há miệng', Face_Pucker:'Chu môi',
  Face_Frown:'Cau mày', Face_Raise:'Nhướng mày', Face_Closed:'Nhắm cả hai mắt',
  Face_TiltLeft:'Nghiêng đầu trái', Face_TiltRight:'Nghiêng đầu phải',
  Face_Nod:'Gật đầu', Face_Shake:'Lắc đầu'
};
const expressions = document.createElement('optgroup');
expressions.label = 'Biểu cảm và chuyển động đầu';
for (const [value, label] of Object.entries(labels))
  (value.startsWith('Face_') ? expressions : el('trigger')).append(new Option(label, value));
el('trigger').append(expressions);

let api, inRoom, desktop, library, manual, scene, photo, busy = false;
let systemAdmin = false;
let bundledStickers = [];
const requests = new Map();
let sequence = 0;
function request(method, value = '') {
  if (!desktop) return api(method, value);
  return new Promise((resolve, reject) => {
    const id = ++sequence;
    requests.set(id, {resolve, reject});
    api.request(method, value, id);
  });
}
window.respond = (id, value, error) => {
  const pending = requests.get(id);
  requests.delete(id);
  if (pending) error ? pending.reject(new Error(error)) : pending.resolve(value);
};
function run(action) {
  return async () => {
    if (busy) return;
    busy = true;
    if (systemAdmin) document.body.classList.add('saving');
    el('apply').disabled = el('save').disabled = true;
    try { await action(); }
    catch (error) { say(error.message); }
    finally {
      busy = false;
      document.body.classList.remove('saving');
      el('apply').disabled = false;
      el('save').disabled = systemAdmin && (!adminItem || el('contents').disabled);
    }
  };
}
function artwork(symbol, legacy = false) {
  const canvas = document.createElement('canvas');
  canvas.width = 320;
  canvas.height = 160;
  const c = canvas.getContext('2d');
  c.lineWidth = 9;
  c.lineJoin = 'round';
  if (symbol === 'glasses') {
    c.strokeStyle = '#151c35';
    c.fillStyle = '#192345';
    c.beginPath(); c.moveTo(5, 50); c.lineTo(315, 50); c.stroke();
    for (const x of [85, 235]) {
      if (legacy) {
        c.beginPath(); c.ellipse(x, 81, 65, 48, 0, 0, Math.PI * 2); c.fill();
      } else {
        c.save(); c.translate(x, 81); c.scale(65, 48);
        c.beginPath(); c.arc(0, 0, 1, 0, Math.PI * 2); c.fill(); c.restore();
      }
      c.fillStyle = '#79dcff';
      c.beginPath(); c.moveTo(x - 40, 78); c.lineTo(x - 19, 53); c.lineTo(x + 4, 53);
      c.lineTo(x - 17, 78); c.fill(); c.fillStyle = '#192345';
    }
  } else if (symbol === 'crown') {
    c.fillStyle = '#ffcc36'; c.strokeStyle = '#ec8714';
    c.beginPath(); c.moveTo(43, 141); c.lineTo(14, 22); c.lineTo(103, 85);
    c.lineTo(160, 10); c.lineTo(217, 85); c.lineTo(306, 22); c.lineTo(277, 141);
    c.closePath(); c.fill(); c.stroke();
    c.fillStyle = '#e83a72'; c.beginPath(); c.arc(160, 97, 22, 0, 2 * Math.PI); c.fill();
  } else {
    c.fillStyle = '#f33967'; c.strokeStyle = '#fff';
    for (const x of [78, 242]) {
      c.beginPath(); c.moveTo(x, 143);
      c.bezierCurveTo(x - 148, 37, x - 37, -18, x, 43);
      c.bezierCurveTo(x + 37, -18, x + 148, 37, x, 143); c.stroke(); c.fill();
    }
  }
  return canvas.toDataURL();
}
function sticker(name, src, trigger = '', anchor = 'eyes') {
  return {id: String(Date.now()) + Math.random(), name, src, trigger, anchor, samples: [], scale: 1};
}
function initial(catalog) {
  return {stickers: catalog.stickers.map(s => sticker(s.name, artwork(s.art), s.trigger, s.anchor)),
    scenes: [], auto: true};
}
function gallery(container, items, selected, select) {
  const root = el(container);
  root.textContent = '';
  for (const item of [null, ...items]) {
    const button = document.createElement('button');
    button.setAttribute('aria-pressed', String(item === selected));
    if (item) {
      const img = document.createElement('img');
      img.src = item.src;
      img.alt = '';
      button.append(img);
      if (item.system) {
        const tag = document.createElement('small');
        tag.textContent = 'Hệ thống';
        button.append(tag);
      }
    }
    if (systemAdmin && item && adminHidden(item)) button.classList.add('hidden-item');
    button.append(item ? item.name : 'Tắt');
    button.title = item && item.trigger ? labels[item.trigger] : button.textContent;
    button.onclick = () => select(item);
    root.append(button);
  }
}
function selectSticker(item) {
  queuePreview();
  manual = item;
  gallery('gallery', library.stickers, manual, selectSticker);
  el('edit').hidden = !item || !!item.system;
  el('copySticker').hidden = !item || !item.system;
  if (systemAdmin) adminSelection(item);
  if (!item) return;
  for (const key of ['name', 'anchor', 'trigger', 'scale']) el(key).value = item[key];
  el('training').hidden = item.trigger !== 'custom';
  el('faceTip').hidden = !item.trigger.startsWith('Face_');
  el('sampleCount').textContent = 'Đã nhận ' + item.samples.length + ' ảnh mẫu';
}
for (const key of ['name', 'anchor', 'scale']) el(key).oninput = () => {
  manual[key] = key === 'scale' ? Number(el(key).value) : el(key).value;
  if (key === 'name') gallery('gallery', library.stickers, manual, selectSticker);
};
el('trigger').onchange = () => {
  const next = el('trigger').value;
  const other = library.stickers.find(s => s !== manual && s.trigger === next);
  if (next && next !== 'custom' && other && !other.system && !systemAdmin) {
    other.trigger = '';
    say('Đã chuyển cử chỉ từ ' + other.name + ' sang ' + manual.name + '.');
  }
  manual.trigger = next;
  selectSticker(manual);
};
el('remove').onclick = () => {
  library.stickers.splice(library.stickers.indexOf(manual), 1);
  selectSticker(null);
};
el('resetSamples').onclick = () => { manual.samples = []; selectSticker(manual); };

function readImage(src) {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error('Không đọc được ảnh.'));
    image.src = src;
  });
}
async function importImage(file, limit, transparent = false) {
  if (systemAdmin && file.size > 4 * 1024 * 1024)
    throw new Error('Ảnh hệ thống tối đa 4 MiB.');
  if (!['image/png', 'image/jpeg'].includes(file.type) || file.size > 12 * 1024 * 1024)
    throw new Error('Hãy chọn ảnh PNG hoặc JPEG tối đa 12 MB.');
  const url = await new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result);
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
  const img = await readImage(url);
  if (systemAdmin) {
    if (img.width > 8192 || img.height > 8192 || img.width * img.height > 16000000)
      throw new Error('Ảnh tối đa 16 triệu điểm ảnh và 8192 px mỗi chiều.');
    return url;
  }
  const factor = Math.min(1, limit / Math.max(img.width, img.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(img.width * factor));
  canvas.height = Math.max(1, Math.round(img.height * factor));
  canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
  return transparent ? canvas.toDataURL() : canvas.toDataURL('image/jpeg', .9);
}
function choose(id, action) {
  el(id).onclick = () => {
    const input = el('files');
    input.value = '';
    input.multiple = id === 'train';
    input.onchange = run(async () => { if (input.files.length) await action(Array.from(input.files)); });
    input.click();
  };
}
choose('newSticker', async ([file]) => {
  const item = sticker(file.name.replace(/\.[^.]+$/, '').slice(0, 45), await importImage(file, 512, true));
  library.stickers.push(item);
  selectSticker(item);
});
choose('train', async files => {
  const target = manual;
  let count = 0;
  for (const file of files) {
    say('Đang đọc tư thế trên thiết bị…');
    const sample = JSON.parse(await request('sample', await importImage(file, 480, true)));
    if (sample) { target.samples.push(sample); count++; }
  }
  if (target === manual) selectSticker(target);
  say('Đã nhận ' + count + '/' + files.length + ' ảnh. Ảnh cần thấy rõ đầu và hai vai.');
});

const design = el('design'), ctx = design.getContext('2d');
function paint() {
  drawBackground(scene, photo, ctx);
}
function drawBackground(scene, photo, ctx) {
  ctx.fillStyle = scene.color;
  ctx.fillRect(0, 0, 1280, 720);
  if (photo) {
    const k = Math.max(1280 / photo.width, 720 / photo.height) * scene.zoom;
    ctx.drawImage(photo, scene.x - photo.width * k / 2, scene.y - photo.height * k / 2,
      photo.width * k, photo.height * k);
  }
  ctx.fillStyle = scene.ink;
  ctx.font = 'bold ' + scene.size + 'px sans-serif';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(scene.text, scene.tx, scene.ty);
}
function flatten() {
  if (!scene || scene.system) return;
  scene.src = design.toDataURL('image/jpeg', .91);
  gallery('backgrounds', library.scenes, scene, selectScene);
  if (systemAdmin && scene === adminItem) previewSample();
}
async function selectScene(item) {
  scene = item;
  photo = null;
  gallery('backgrounds', library.scenes, scene, selectScene);
  el('designer').hidden = !item || !!item.system;
  el('copyScene').hidden = !item || !item.system;
  if (systemAdmin) adminSelection(item);
  if (!item) { queuePreview(); return; }
  for (const key of ['color', 'ink', 'text', 'zoom', 'size']) el(key).value = item[key];
  if (item.photo) {
    const image = await readImage(item.photo);
    if (item !== scene) return;
    photo = image;
  }
  paint();
  flatten();
  queuePreview();
}
for (const key of ['color', 'ink', 'text', 'zoom', 'size']) {
  el(key).oninput = () => {
    scene[key] = ['zoom', 'size'].includes(key) ? Number(el(key).value) : el(key).value;
    paint();
  };
  el(key).onchange = flatten;
}
el('newScene').onclick = () => {
  const item = {name:'Phông ' + (library.scenes.length + 1), color:'#385a89', ink:'#ffffff',
    text:'', size:58, x:640, y:360, tx:640, ty:105, zoom:1, photo:'', src:''};
  library.scenes.push(item);
  selectScene(item);
};
choose('photo', async ([file]) => {
  const current = scene;
  current.photo = await importImage(file, 1600, file.type === 'image/png');
  if (current === scene) await selectScene(current);
});
el('clearPhoto').onclick = () => { scene.photo = ''; selectScene(scene); };
el('removeScene').onclick = () => {
  library.scenes.splice(library.scenes.indexOf(scene), 1);
  selectScene(null);
};
let drag;
function position(event) {
  const r = design.getBoundingClientRect();
  return [(event.clientX - r.left) * 1280 / r.width, (event.clientY - r.top) * 720 / r.height];
}
design.onpointerdown = event => {
  const [x, y] = position(event);
  const text = scene.text && Math.abs(y - scene.ty) < scene.size &&
    Math.abs(x - scene.tx) < ctx.measureText(scene.text).width / 2 + 24;
  const key = text ? 't' : '';
  drag = {key, dx:x - scene[key + 'x'], dy:y - scene[key + 'y']};
  design.setPointerCapture(event.pointerId);
};
design.onpointermove = event => {
  if (!drag) return;
  const [x, y] = position(event);
  scene[drag.key + 'x'] = systemAdmin ? Math.max(0, Math.min(1280, x - drag.dx)) : x - drag.dx;
  scene[drag.key + 'y'] = systemAdmin ? Math.max(0, Math.min(720, y - drag.dy)) : y - drag.dy;
  paint();
};
design.onpointerup = design.onpointercancel = () => { drag = null; flatten(); queuePreview(); };

function tab(name) {
  for (const panel of ['Sticker', 'Filter', 'Scene']) {
    el(panel.toLowerCase() + 's').hidden = panel !== name;
    el('tab' + panel).setAttribute('aria-pressed', String(panel === name));
  }
}
for (const name of ['Sticker', 'Filter', 'Scene']) el('tab' + name).onclick = () => tab(name);
function selection() {
  flatten();
  const incomplete = library.stickers.find(s => s.trigger === 'custom' && s.samples.length < 2);
  if (incomplete) throw new Error('Cần thêm ảnh mẫu cho ' + incomplete.name + ' hoặc chọn cách kích hoạt khác.');
  library.auto = el('auto').checked;
  library.manual = manual && manual.id;
  library.background = library.scenes.indexOf(scene);
  return {manual:library.manual, auto:library.auto,
    stickers:library.stickers.filter(s => !s.system || s === manual || (library.auto && s.trigger)),
    background:scene ? scene.src : '', filter:filterRecipe()};
}
el('save').onclick = run(async () => {
  selection();
  await request('save', JSON.stringify(personalLibrary()));
  say('Đã lưu trên thiết bị này.');
});
// Only refresh a preview the user has already opened. Serialize updates
// so a slow decode cannot overwrite a newer edit or restart a stopped camera.
let previewing = false, previewTimer, applying, lastPreview;
// Keep native frames on the JavaFX side. Only send geometry when the card moves.
let lastSlot;
function trackPreview() {
  if (!previewing) return;
  const rect = el('nativePreview').getBoundingClientRect();
  const slot = [rect.left, rect.top, rect.width, rect.height];
  if (!lastSlot || slot.some((v, i) => v !== lastSlot[i])) {
    api.positionPreview(...slot);
    lastSlot = slot;
  }
  requestAnimationFrame(trackPreview);
}
function queuePreview() {
  if (!previewing) return;
  clearTimeout(previewTimer);
  previewTimer = setTimeout(async () => {
    if (!previewing) return;
    if (busy || applying) { queuePreview(); return; }
    try {
      const value = JSON.stringify(selection());
      if (value === lastPreview) return;
      applying = request('apply', value);
      await applying;
      lastPreview = value;
      if (previewing) say('Đang thử riêng tư · Tự động cập nhật');
    } catch (error) {
      say(error.message);
    } finally {
      applying = null;
    }
  }, 180);
}
document.addEventListener('input', queuePreview);
document.addEventListener('change', queuePreview);
el('apply').onclick = run(async () => {
  const settings = selection();
  say('Đang chuẩn bị camera…');
  await request('apply', JSON.stringify(settings));
  if (!inRoom) {
    el('stop').hidden = false;
    el('apply').hidden = true;
    lastPreview = JSON.stringify(settings);
    previewing = true;
    if (desktop && api.positionPreview) trackPreview();
    queuePreview();
  }
  if (inRoom && !el('notice').hidden) say('Đã cập nhật filter và phông nền. Sticker đang tắt theo quyền của phòng.');
  else say(inRoom ? 'Đã áp dụng cho camera của bạn.' : 'Đang thử riêng tư · Tự động cập nhật');
});
el('stop').onclick = run(async () => {
  previewing = false;
  if (lastSlot) {
    api.positionPreview(0, 0, 0, 0);
    lastSlot = null;
  }
  clearTimeout(previewTimer);
  if (applying) await applying.catch(() => {});
  await request('stop');
  el('apply').hidden = false;
  el('stop').hidden = true;
  el('apply').textContent = 'Thử với camera';
  say('Đã tắt camera thử.');
});
window.setPermission = allowed => {
  const locked = inRoom && !allowed;
  el('notice').hidden = !locked;
  if (locked && !el('stickers').hidden) tab('Filter');
  el('tabSticker').disabled = locked;
};
window.startStudio = async (bridge, meeting, allowed, native, catalogJson, mode) => {
  api = bridge; inRoom = meeting; desktop = native;
  systemAdmin = mode === 'admin';
  document.body.classList.toggle('desktop', desktop);
  document.body.classList.toggle('explore', !meeting);
  el('preview').hidden = meeting;
  el('camera').hidden = desktop;
  if (desktop && !meeting) {
    const slot = document.createElement('div');
    slot.id = 'nativePreview';
    el('preview').prepend(slot);
  }
  if (meeting) el('apply').textContent = 'Áp dụng';
  window.setPermission(allowed);
  try {
    if (systemAdmin) { await startAdmin(); return; }
    const catalog = JSON.parse(catalogJson || 'null') || JSON.parse(await request('catalog'));
    const saved = await request('load');
    bundledStickers = catalog.stickers;
    library = saved ? JSON.parse(saved) : initial(catalog);
    const lastFilter = library.filterId;
    setupFilters(catalog.filters);
    if (mode === 'member' && !activeFilter && lastFilter) library.filterId = lastFilter;
    el('auto').checked = library.auto;
    selectSticker(library.stickers.find(s => s.id === library.manual) || null);
    await selectScene(library.scenes[library.background] || null);
    say('Ảnh và mẫu cử chỉ chỉ được lưu trên thiết bị này.');
    el('apply').disabled = el('save').disabled = false;
    if (mode === 'member') await refreshEffects();
  } catch (error) { say(error.message); }
};
