'use strict';

// This worker receives only a user-selected frame or crop. Never send pixel data to an endpoint.
const base = new URL('scan-assets/', self.location.href);
let core, engine;

async function initText() {
  importScripts(new URL('tesseract-core-lstm.wasm.js', base).href);
  core = await TesseractCore({printErr: () => {}});
  await Promise.all(['vie', 'eng'].map(async lang => {
    const name = lang + '.traineddata';
    const res = await fetch(new URL(name, base));
    if (!res.ok) throw Error('Missing language');
    core.FS.writeFile(name, new Uint8Array(await res.arrayBuffer()));
  }));
  engine = new core.TessBaseAPI();
  if (engine.Init(null, 'vie+eng', 1) !== 0) throw Error('Cannot load OCR');
  engine.SetVariable('tessedit_pageseg_mode', '11');
}

async function text({data, width, height}) {
  if (!engine) await initText();
  const size = width * height;
  const ptr = core._malloc(size);
  if (!ptr) throw Error('Image too large');
  try {
    for (let i = 0, j = 0; i < size; i++, j += 4) {
      core.setValue(ptr + i, (77 * data[j] + 150 * data[j+1] + 29 * data[j+2]) >> 8, 'i8');
    }
    engine.SetImage(ptr, width, height, 1, width);
    engine.SetSourceResolution(150);
    if (engine.Recognize(null) !== 0) throw Error('OCR failed');
    return engine.GetTSVText(0);
  } finally {
    engine.Clear();
    core._free(ptr);
  }
}

async function qr(image) {
  importScripts(new URL('reader.js', base).href);
  ZXingWASM.prepareZXingModule({
    overrides: { locateFile: () => new URL('zxing_reader.wasm', base).href }
  });
  const codes = await ZXingWASM.readBarcodes(image, {formats: ['QRCode'], maxNumberOfSymbols: 32});
  return codes.map(({text, position}) => ({text, position}));
}

self.onmessage = async ({data}) => {
  try {
    self.postMessage(data.qr ? await qr(data.image) : await text(data.image));
  } catch {
    self.postMessage(null);
  }
};
