// Run with node test/browser/filters_check.mjs. No camera or remote dependencies.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import {videoFilter} from '../../web/effects/filters.mjs';

const read = name => fs.readFileSync(new URL('../../web/effects/' + name, import.meta.url), 'utf8');
const {readRecipe} = vm.runInNewContext(read('studio.filters.js') + '\n({readRecipe})');
const presets = JSON.parse(read('studio.json')).filters;
for (const {id, ...preset} of presets) {
  const filter = readRecipe({version:1, ...preset});
  assert.deepEqual(readRecipe(JSON.parse(JSON.stringify(filter))), filter);
}
assert.throws(() => readRecipe({version:1, name:'Test', art:'file.png'}));
assert.throws(() => readRecipe({version:1, name:'Test', smooth:101}));
assert.throws(() => readRecipe({version:3, name:'Test'}));

const data = new Uint8ClampedArray(120 * 120 * 4);
const ctx = {canvas:{width:120, height:120}, getImageData:() => ({data}), putImageData() {}};
const recipe = values => readRecipe({version:1, name:'Test', ...values});
const mono = videoFilter(recipe({saturation:-100}));
data.set([212, 135, 76, 255]);
assert.equal(mono.needsFace, false);
mono.render(ctx, null);
assert.equal(data[0], data[1]);
assert.equal(data[0], data[2]);

const glow = videoFilter(recipe({glow:80}));
assert.equal(glow.needsFace, true);
const point = (x,y) => ({x,y});
glow.render(ctx, {left:point(.35,.35), right:point(.65,.35), lips:point(.5,.5)});
assert.ok(data[(52 * 120 + 70) * 4] > 10);
assert.equal(data[(5 * 120 + 5) * 4], 0);
const face = {left:point(.35,.35), right:point(.65,.35), lips:point(.5,.65), nose:point(.5,.5), brow:.5};
const original = Uint8ClampedArray.from(data, (_, i) => i % 4 === 3 ? 255 : (i * 73) % 251);
for (const {id, ...preset} of presets) {
  data.set(original);
  let drewArt = false;
  Object.assign(ctx, {save() {}, restore() {}, translate() {}, rotate() {}, drawImage() { drewArt = true; }});
  videoFilter(recipe(preset), preset.accessory ? {} : null).render(ctx, face);
  if (preset.accessory) assert.ok(drewArt, id);
  else assert.ok(data.some((value, i) => value !== original[i]), id);
}
console.log('Filter format, color and facial region passed');
