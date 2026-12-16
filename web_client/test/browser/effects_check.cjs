// Run with node test/browser/effects_check.cjs. No network, webcam or model files needed.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
let now = 10, tick, request, selection, labels = [], stopped = false;
let failNext = false, terminated = 0;
const raw = {getTracks: () => [{stop: () => { stopped = true; }}], getVideoTracks: () => [{}]};
const stream = {getTracks: () => [], getVideoTracks: () => [{}]};
const video = {
  videoWidth: 480, videoHeight: 270, currentTime: 0, play: async () => {},
  requestVideoFrameCallback: callback => { tick = callback; }
};
const ctx = {
  save() {}, restore() {}, translate() {}, rotate() {},
  drawImage(image) { selection = image === video ? null : image.src; }
};
function canvas() {
  return {captureStream: () => stream, getContext() { ctx.canvas = this; return ctx; }};
}
const frame = {contentWindow: {
  document: {getElementById: () => ({})},
  startStudio(bridge) { request = bridge; },
  setPermission() {}
}};
const points = Array.from({length: 17}, (_, i) => ({x:i / 20, y:.4, visibility:1}));
const context = {
  URL, window:{}, console:{error:() => {}}, performance:{now: () => now},
  document: {
    currentScript:{src:'https://localhost/effects/camera.js'},
    createElement: tag => tag === 'video' ? video : canvas()
  },
  Image: class { width = 80; height = 40; async decode() {} },
  createImageBitmap: async () => ({}),
  Worker: class {
    postMessage({hands, facial}) {
      if (failNext) {
        failNext = false;
        this.onerror({message:'temporary load failure'});
        return;
      }
      if (facial) this.onmessage({data:{labels, face:{left:points[2], right:points[5]}}});
      else this.onmessage({data:hands ? {labels, hands:[]} : {points, width:480, height:270}});
    }
    terminate() { terminated++; }
  }
};
vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../../web/effects/camera.js'), 'utf8'), context);
const effects = context.window.mmrEffects;
async function next(gesture) {
  now += 50;
  labels = gesture ? [gesture] : [];
  video.currentTime = now / 1000;
  tick();
  await new Promise(resolve => setImmediate(resolve));
  return selection;
}
(async () => {
  effects.mount(frame, 'local-test', true);
  await request('apply', JSON.stringify({
    manual:'default', auto:true, background:'',
    stickers:[
      {id:'default', src:'manual', trigger:'', scale:1},
      {id:'gesture', src:'automatic', trigger:'Victory', scale:1}
    ]
  }));
  const camera = await effects.camera(raw);
  assert.equal(await next('Victory'), null);
  effects.permission(true, false);
  assert.equal(await next('Victory'), 'manual');
  assert.equal(await next(), 'manual');
  assert.equal(await next('Victory'), 'manual');
  assert.equal(await next('Victory'), 'automatic');
  assert.equal(await next(), 'manual');
  await request('apply', JSON.stringify({
    manual:'default', auto:true, background:'',
    stickers:[
      {id:'default', src:'manual', trigger:'', scale:1},
      {id:'face', src:'smile', trigger:'Face_Smile', scale:1}
    ]
  }));
  assert.equal(await next('Face_Smile'), 'manual');
  assert.equal(await next('Face_Smile'), 'smile');
  assert.equal(await next(), 'manual');
  failNext = true;
  assert.equal(await next('Face_Smile'), null);
  now += 250;
  assert.equal(await next('Face_Smile'), 'manual');
  assert.equal(await next('Face_Smile'), 'smile');
  const beforeRevoke = terminated;
  effects.permission(false, false);
  assert.equal(await next('Face_Smile'), null);
  assert.ok(terminated > beforeRevoke);
  effects.permission(false, true);
  effects.permission(true, false);
  assert.equal(await next('Victory'), null);
  effects.stop(camera);
  effects.unmount(frame);
  assert.equal(stopped, true);
  console.log('Camera effects and room permissions passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
