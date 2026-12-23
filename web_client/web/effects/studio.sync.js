'use strict';

// Both transports use the same bounded messages. Keep the welcome frame small.
const effectKinds = ['STICKER', 'FILTER', 'BACKGROUND'];
let refreshGeneration = 0, imageCache = new Map(), appliedRevision = '';
const paceEffects = () => new Promise(resolve => setTimeout(resolve, 30));
async function effectRequest(method, body) {
  return JSON.parse(await request(method, JSON.stringify(body)));
}
async function systemImage(kind, row, current) {
  if (!row.hash) return '';
  if (imageCache.has(row.hash)) return imageCache.get(row.hash);
  let offset = 0, mime;
  const parts = [];
  while (offset < row.bytes) {
    if (!current()) throw new Error('Danh mục đã thay đổi.');
    await paceEffects();
    const part = await effectRequest('image', {kind, id:row.id, hash:row.hash, offset});
    if (part.next <= offset || part.next > row.bytes || !['image/png','image/jpeg'].includes(part.mime))
      throw new Error('Dữ liệu ảnh không hợp lệ.');
    mime = part.mime;
    parts.push(part.data);
    offset = part.next;
  }
  return 'data:' + mime + ';base64,' + parts.join('');
}

async function materialize(kind, row, current, images) {
  const src = await systemImage(kind, row, current);
  if (src) images.set(row.hash, src);
  const id = 'system-' + row.id, opt = row.options;
  if (kind === 'FILTER') return {id:row.id, ...readRecipe({version:1, name:row.name, ...opt})};
  if (kind === 'STICKER') {
    return {...sticker(row.name, src || artwork(opt.art), opt.trigger, opt.anchor),
      id, scale:opt.scale || 1, system:!systemAdmin};
  }
  const item = {...opt, id, name:row.name, photo:src, system:!systemAdmin};
  const canvas = document.createElement('canvas');
  canvas.width = 1280; canvas.height = 720;
  drawBackground(item, src ? await readImage(src) : null, canvas.getContext('2d'));
  item.src = canvas.toDataURL('image/jpeg', .91);
  return item;
}

// Store references to the system selection, never a second editable copy of the whole catalog.
function personalLibrary() {
  const scenes = library.scenes.filter(s => !s.system);
  return {...library, scenes, stickers:library.stickers.filter(s => !s.system),
    background:scenes.indexOf(scene), systemBackground:scene && scene.system ? scene.id : ''};
}
function copySticker() {
  if (!manual || !manual.system) return;
  const item = sticker(manual.name, manual.src, manual.trigger, manual.anchor);
  item.scale = manual.scale;
  library.stickers.unshift(item);
  selectSticker(item);
}
function copyScene() {
  if (!scene || !scene.system) return;
  const {system, id, ...item} = scene;
  library.scenes.unshift(item);
  selectScene(item);
}

// The first client version stored the three built-ins as ordinary local stickers.
// Only migrate exact originals, including the artwork. Keep personal edits untouched.
function migrateBundled(originals) {
  const stock = originals.map(s => ({...s, src:artwork(s.art)}));
  const glasses = stock.find(s => s.art === 'glasses');
  if (glasses) stock.push({...glasses, src:artwork('glasses', true)});
  library.stickers = library.stickers.filter(item => {
    const match = stock.find(s => s.name === item.name && s.src === item.src &&
      s.trigger === item.trigger && s.anchor === item.anchor && item.scale === 1 && !item.samples.length);
    if (!match) return true;
    if (item === manual || library.manual === item.id) library.manual = 'system-' + match.art;
    return false;
  });
}

async function refreshEffects() {
  if (!library || systemAdmin) return;
  const generation = ++refreshGeneration, current = () => generation === refreshGeneration;
  try {
    const groups = {}, revisions = [], images = new Map();
    for (const kind of effectKinds) {
      const rows = [];
      let revision, page;
      do {
        if (!current()) return;
        await paceEffects();
        page = await effectRequest('page', {kind, offset:rows.length});
        if (revision !== undefined && page.revision !== revision) throw new Error('STALE_EFFECT');
        revision = page.revision;
        rows.push(...page.items);
      } while (page.more);
      if (!revision) return; // No publication yet. Use the installed presets.
      revisions.push(revision);
      groups[kind] = rows;
    }
    if (!current() || appliedRevision === revisions.join('/')) return;
    for (const kind of effectKinds) {
      const ready = [];
      for (const item of groups[kind]) {
        if (!current()) return;
        ready.push(await materialize(kind, item, current, images));
      }
      groups[kind] = ready;
    }
    if (!current()) return;
    imageCache = images;
    if (!appliedRevision) migrateBundled(bundledStickers);
    const chosen = manual && library.stickers.includes(manual) ? manual.id : (appliedRevision ? '' : library.manual);
    const backdrop = scene && scene.system ? scene.id : (appliedRevision ? '' : library.systemBackground);
    library.stickers = [...library.stickers.filter(s => !s.system), ...groups.STICKER];
    library.scenes = [...library.scenes.filter(s => !s.system), ...groups.BACKGROUND];
    el('copySticker').onclick = copySticker;
    el('copyScene').onclick = copyScene;
    selectSticker(library.stickers.find(s => s.id === chosen) || null);
    if (!scene || scene.system) await selectScene(library.scenes.find(s => s.id === backdrop) || null);
    else gallery('backgrounds', library.scenes, scene, selectScene);
    if (!current()) return;
    setupFilters(groups.FILTER);
    appliedRevision = revisions.join('/');
    say('Đã đồng bộ hiệu ứng hệ thống. Thư viện riêng được giữ trên thiết bị.');
    queuePreview();
  } catch (_) {
    if (current()) say('Chưa tải được hiệu ứng hệ thống. Mở lại Khám phá để thử lại.');
  }
}
window.refreshEffects = refreshEffects;
