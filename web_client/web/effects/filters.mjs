// Shared percentage ranges and eye-relative geometry with the Windows renderer.
export function videoFilter(f, art) {
  const k = f.amount / 10000, strength = f.amount / 100;
  const tone = f.brightness || f.contrast || f.saturation || f.warmth;
  const shape = f.smooth || f.glow || f.eyes || f.mouth || f.cheeks || f.head || f.stretch || f.twist;
  const contrast = 1 + k * f.contrast, saturation = 1 + k * f.saturation;
  const offset = 128 * (1 - contrast) + strength * f.brightness * 1.5, warmth = strength * f.warmth * .48;

  function tint(data) {
    for (let i = 0; i < data.length; i += 4) {
      const r = data[i], g = data[i+1], b = data[i+2];
      const grey = .299 * r + .587 * g + .114 * b;
      data[i] = (grey + (r - grey) * saturation) * contrast + offset + warmth;
      data[i+1] = (grey + (g - grey) * saturation) * contrast + offset;
      data[i+2] = (grey + (b - grey) * saturation) * contrast + offset - warmth;
    }
  }

  let copy;
  function reshape(ctx, geometry, lips) {
    const {span, cx, cy, cos, sin} = geometry;
    const x0 = Math.max(0, Math.floor(cx - 2.4 * span)), y0 = Math.max(0, Math.floor(cy - 2.4 * span));
    const rw = Math.min(ctx.canvas.width, Math.floor(cx + 2.4 * span)) - x0;
    const rh = Math.min(ctx.canvas.height, Math.floor(cy + 2.4 * span)) - y0;
    if (rw < 2 || rh < 2) return;
    const region = ctx.getImageData(x0, y0, rw, rh);
    if (!copy || copy.length < region.data.length) copy = new Uint8ClampedArray(region.data.length);
    copy.set(region.data);
    const lx = lips.x * ctx.canvas.width - cx, ly = lips.y * ctx.canvas.height - cy;
    const lipX = (lx * cos + ly * sin) / span, lipY = (ly * cos - lx * sin) / span;
    const step = Math.max(1, Math.floor(span * .025));
    for (let y = 0; y < rh; y++) for (let x = 0; x < rw; x++) {
      const u = ((x + x0 - cx) * cos + (y + y0 - cy) * sin) / span;
      const v = ((y + y0 - cy) * cos - (x + x0 - cx) * sin) / span;
      const radius = u * u + (v - .3) ** 2;
      if (radius > 4) continue;
      const eye = u < 0 ? -.5 : .5, weight = (1 - radius / 4) ** 2 * k;
      const eyeWeight = Math.max(0, 1 - ((u - eye) ** 2 + v * v) / .21) ** 2;
      const lipWeight = Math.max(0, 1 - ((u - lipX) ** 2 + (v - lipY) ** 2) / .48) ** 2;
      const a = u - weight * (u * Math.min(80, .54 * f.head + .65 * f.cheeks) + (v - .3) * f.twist)
        - k * (.62 * f.eyes * (u - eye) * eyeWeight + .75 * f.mouth * (u - lipX) * lipWeight);
      const b = v - weight * ((v - .3) * Math.min(80, .54 * f.head + .7 * f.stretch) - u * f.twist)
        - k * .62 * f.eyes * v * eyeWeight;
      const sx = Math.max(0, Math.min(rw - 1, Math.round(cx + span * (a * cos - b * sin)) - x0));
      const sy = Math.max(0, Math.min(rh - 1, Math.round(cy + span * (a * sin + b * cos)) - y0));
      const src = (sy * rw + sx) * 4, dst = (y * rw + x) * 4;
      const skin = Math.min(1, Math.max(0, (1 - u*u / 1.12 - (v-.3) ** 2 / 1.8) * 3))
        * (1 - Math.max(eyeWeight, lipWeight)) * strength;
      const soften = skin && (f.smooth || f.glow) && sx >= step && sy >= step && sx + step < rw && sy + step < rh;
      for (let channel = 0; channel < 3; channel++) {
        const i = src + channel, c = copy[i];
        const avg = soften ? (copy[i-step*4] + copy[i+step*4] + copy[i-rw*step*4] + copy[i+rw*step*4]) * .25 : c;
        region.data[dst+channel] = c + skin * (f.glow * .52 + f.smooth * (avg - c) * .008);
      }
    }
    ctx.putImageData(region, x0, y0);
  }

  function render(ctx, face) {
    const {width, height} = ctx.canvas;
    if (tone) {
      const frame = ctx.getImageData(0, 0, width, height);
      tint(frame.data);
      ctx.putImageData(frame, 0, 0);
    }
    if (!face || (!shape && !art)) return;
    const {left,right,nose,lips,brow} = face;
    const dx = (right.x - left.x) * width, dy = (right.y - left.y) * height;
    const span = Math.hypot(dx,dy);
    if (span < 4) return;
    const cx = (left.x + right.x) * width / 2, cy = (left.y + right.y) * height / 2;
    if (shape) reshape(ctx, {span, cx, cy, cos:dx/span, sin:dy/span}, lips);
    if (art) {
      const pup = f.accessory === 'pup', w = span * (pup ? .95 : 2.65);
      const offset = f.accessory === 'cat' ? -1.38 - .18 * brow : 0;
      ctx.save();
      ctx.globalAlpha = strength;
      ctx.translate(pup ? nose.x * width : cx, pup ? nose.y * height : cy);
      ctx.rotate(Math.atan2(dy, dx));
      ctx.drawImage(art, -w / 2, offset * span - w / 4, w, w / 2);
      ctx.restore();
    }
  }
  return {render, needsFace:Boolean(shape || art)};
}
