'use strict';
const controls = {
  amount:'Cường độ', brightness:'Độ sáng', contrast:'Tương phản', saturation:'Độ bão hòa',
  warmth:'Độ ấm', smooth:'Mịn da', glow:'Sáng da', eyes:'Mắt to', cheeks:'Má tròn',
  mouth:'Miệng rộng', head:'Đầu to', stretch:'Mặt dài', twist:'Xoáy mặt'
};
const minimum = key => ['brightness','contrast','saturation','warmth'].includes(key) ? -100 : 0;
let presets, activeFilter;

function readRecipe(value) {
  const keys = ['version', 'name', 'accessory', ...Object.keys(controls)];
  if (!value || value.version !== 1 || typeof value.name !== 'string' || !value.name.trim() ||
      value.name.length > 45 || Object.keys(value).some(k => !keys.includes(k)))
    throw new Error('Filter không đúng định dạng. Mở hướng dẫn để xem tệp mẫu phiên bản 1.');
  const recipe = {version:1, name:value.name.trim(), accessory:value.accessory === undefined ? '' : value.accessory};
  if (!['', 'cat', 'pup', 'mask'].includes(recipe.accessory)) throw new Error('Phụ kiện AR không hợp lệ.');
  for (const [key, title] of Object.entries(controls)) {
    const number = value[key] === undefined ? (key === 'amount' ? 100 : 0) : value[key];
    if (!Number.isInteger(number) || number < minimum(key) || number > 100)
      throw new Error(title + ' cần là số nguyên từ ' + minimum(key) + ' đến 100.');
    recipe[key] = number;
  }
  return recipe;
}

function accessoryArt(type) {
  if (!type) return '';
  const canvas = document.createElement('canvas');
  canvas.width = 512;
  canvas.height = 256;
  const c = canvas.getContext('2d');
  function oval(x,y,rx,ry,color) {
    c.fillStyle = color;
    c.beginPath();
    c.ellipse(x,y,rx,ry,0,0,Math.PI*2);
    c.fill();
  }
  if (type === 'cat') {
    for (let i = 0; i < 2; i++) {
      c.fillStyle = '#392e56';
      c.beginPath(); c.moveTo(15,228); c.quadraticCurveTo(10,-18,47,14);
      c.lineTo(215,160); c.closePath(); c.fill();
      c.fillStyle = '#ff92ac';
      c.beginPath(); c.moveTo(44,188); c.lineTo(49,58); c.lineTo(167,147); c.fill();
      c.translate(512,0); c.scale(-1,1);
    }
  } else if (type === 'pup') {
    for (const x of [151,361]) {
      oval(x,160,120,88,'#ffdbad');
      for (const d of [-35,0,35]) oval(x+d,155+Math.abs(d),9,9,'#965137');
    }
    oval(256,85,107,74,'#392b3a'); oval(231,53,37,15,'#937386');
  } else {
    for (const x of [159,353]) oval(x,128,148,97,'#342564');
    for (const x of [159,353]) {
      for (let i = 0; i < 16; i++)
        oval(x+Math.cos(i*Math.PI/8)*117,128+Math.sin(i*Math.PI/8)*74,8,8,'#ffda71');
      c.globalCompositeOperation = 'destination-out';
      oval(x,128,74,43,'black');
      c.globalCompositeOperation = 'source-over';
    }
  }
  return canvas.toDataURL();
}

function filterRecipe() {
  if (!activeFilter) return null;
  const {id, ...value} = activeFilter;
  const recipe = readRecipe(value);
  return recipe.amount ? {...recipe, art:accessoryArt(recipe.accessory)} : null;
}

function filterButtons() {
  const gallery = el('filterGallery');
  gallery.textContent = '';
  for (const preset of [null, ...library.filters, ...presets]) {
    const button = document.createElement('button'), icon = document.createElement('span');
    const symbols = {mono:'◑',film:'▣',sun:'☀',ice:'❄',studio:'☼',soft:'✧',bright:'✦',
      eyes:'◉ ◉',cheeks:'◡',grin:'◠‿◠',bobble:'●',long:'↕',twist:'◎',cat:'ฅ',pup:'ᴥ',mask:'◒ ◒'};
    icon.textContent = preset ? symbols[preset.id] || '★' : '∅';
    if (systemAdmin && preset && adminHidden(preset)) button.classList.add('hidden-item');
    icon.setAttribute('aria-hidden','true');
    button.title = preset ? preset.name : 'Tắt filter';
    button.append(icon, preset ? preset.name : 'Tắt');
    button.setAttribute('aria-pressed', String(activeFilter === preset));
    button.onclick = () => chooseFilter(preset);
    gallery.append(button);
  }
}

function chooseFilter(item) {
  queuePreview();
  activeFilter = item;
  library.filterId = item ? item.id : '';
  filterButtons();
  el('filterEdit').hidden = !item;
  if (systemAdmin) adminSelection(item);
  if (!item) return;
  el('filterName').value = item.name;
  el('accessory').value = item.accessory;
  for (const key of Object.keys(controls)) {
    el('f-' + key).value = item[key];
    el('v-' + key).textContent = item[key];
  }
  el('deleteFilter').hidden = systemAdmin || presets.includes(item);
  if (systemAdmin) {
    el('filterTip').textContent = 'Chỉnh thông số rồi lưu bản nháp để giữ thay đổi trên máy chủ.';
    return;
  }
  el('filterTip').textContent = presets.includes(item)
    ? 'Chỉnh mẫu sẽ tạo bản riêng. Mẫu gốc luôn được giữ lại.'
    : 'Bấm Lưu thư viện để giữ filter này trên thiết bị.';
}

function createFilter(recipe) {
  const item = {...recipe, id:'user-' + Date.now() + '-' + Math.random()};
  library.filters.push(item);
  chooseFilter(item);
}

function editFilter(key, value) {
  if (presets.includes(activeFilter)) {
    const name = key === 'name' ? value : (activeFilter.name + ' riêng').slice(0,45);
    createFilter({...activeFilter, name});
  }
  activeFilter[key] = value;
  if (key === 'name') filterButtons();
}

function setupFilters(entries) {
  presets = entries.map(({id, ...value}) => ({id, ...readRecipe({version:1, ...value})}));
  library.filters = library.filters || [];
  const area = el('adjustments');
  area.textContent = el('fieldGuide').textContent = '';
  let group;
  for (const [key,title] of Object.entries(controls)) {
    if (['brightness','smooth','eyes'].includes(key)) {
      group = document.createElement('details');
      const summary = document.createElement('summary');
      summary.textContent = {brightness:'Màu sắc và ánh sáng',smooth:'Làm đẹp',eyes:'Biến đổi khuôn mặt'}[key];
      group.append(summary);
      area.append(group);
    }
    const input = document.createElement('input'), label = document.createElement('label');
    const output = document.createElement('output');
    input.type = 'range';
    input.min = minimum(key);
    input.max = 100;
    input.id = 'f-' + key;
    output.id = 'v-' + key;
    input.oninput = () => {
      const value = Number(input.value);
      editFilter(key, value);
      input.value = output.textContent = value;
    };
    label.append(title, input, output);
    (group || area).append(label);
    const row = document.createElement('div'), code = document.createElement('code');
    code.textContent = key;
    row.append(code, ' · ' + title + ' (' + input.min + ' đến 100)');
    el('fieldGuide').append(row);
  }
  el('filterName').oninput = e => editFilter('name', e.target.value);
  el('accessory').onchange = e => {
    const value = e.target.value;
    editFilter('accessory', value);
    e.target.value = value;
  };
  el('newFilter').onclick = () => createFilter(readRecipe({version:1, name:systemAdmin ? 'Filter mới' : 'Filter của tôi'}));
  el('deleteFilter').onclick = () => {
    library.filters = library.filters.filter(item => item !== activeFilter);
    chooseFilter(null);
  };
  el('importFilter').onclick = () => { el('filterFile').value = ''; el('filterFile').click(); };
  el('filterFile').onchange = run(async () => {
    const file = el('filterFile').files[0];
    if (!file) return;
    if (!/\.json$/i.test(file.name) || file.size > 16384) throw new Error('Chọn tệp .json tối đa 16 KB.');
    const json = await new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result);
      reader.onerror = () => reject(reader.error);
      reader.readAsText(file, 'UTF-8');
    });
    let parsed;
    try { parsed = JSON.parse(json); } catch (_) { throw new Error('Tệp JSON không hợp lệ.'); }
    createFilter(readRecipe(parsed));
    say('Đã nhập filter. Bấm Lưu thư viện để giữ lại.');
  });
  el('exportFilter').onclick = run(async () => {
    const {id, ...value} = activeFilter;
    const data = JSON.stringify(readRecipe(value), null, 2);
    if (desktop) {
      if (!await request('export', data)) return;
    } else {
      const link = document.createElement('a');
      link.href = URL.createObjectURL(new Blob([data], {type:'application/json'}));
      link.download = 'MiniMeeting-filter.json';
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 1000);
    }
    say('Đã xuất thông số filter thành tệp JSON.');
  });
  chooseFilter([...library.filters, ...presets].find(item => item.id === library.filterId) || null);
}
