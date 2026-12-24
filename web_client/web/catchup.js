(() => {
  'use strict';
  const mime = 'audio/webm; codecs="opus"';
  const now = () => Math.floor(performance.now());
  const pages = [];
  let battery, queriedBattery = false;
  let capture, player, problem = '', bytes = 0, gap = false, pressure = false;
  const end = () => pages.length ? pages.at(-1).time + 1000 : -1;
  function expire() {
    const cutoff = now() - 600000;
    while (pages.length && (pages[0].time < cutoff || pages.length > 600 || bytes > 3000000)) {
      bytes -= pages.shift().data.byteLength;
    }
  }

  // Tiny WebM audio stream: header once per seek, then independent one-second Opus clusters.
  function join(...parts) {
    const out = new Uint8Array(parts.reduce((n,p) => n+p.length, 0));
    let pos = 0;
    for (const p of parts) { out.set(p,pos); pos += p.length; }
    return out;
  }
  function uint(n) {
    const out = [n & 255];
    while ((n >>>= 8) > 0) out.unshift(n & 255);
    return out;
  }
  function tag(id, data) {
    const n = data.length;
    if (n >= 16383) throw new RangeError('WebM element exceeds page budget');
    return join(uint(id), n < 127 ? [128+n] : [64+(n>>8),n&255],data);
  }
  const text = s => new TextEncoder().encode(s);
  const header = join(
    tag(0x1a45dfa3, join(tag(0x4286,[1]),tag(0x42f7,[1]),tag(0x42f2,[4]),tag(0x42f3,[8]),
      tag(0x4282,text('webm')),tag(0x4287,[4]),tag(0x4285,[2]))),
    [0x18,0x53,0x80,0x67,0xff],
    tag(0x1549a966,join(tag(0x2ad7b1,uint(1000000)),tag(0x4d80,text('MMR')),tag(0x5741,text('MMR')))),
    tag(0x1654ae6b, tag(0xae,join(tag(0xd7,[1]), tag(0x73c5,[1]), tag(0x83,[2]),
      tag(0x86,text('A_OPUS')), tag(0x63a2,join(text('OpusHead'),[1,1,0,0,128,187,0,0,0,0,0])),
      tag(0xe1,join(tag(0xb5,[0x47,0x3b,0x80,0x00]),tag(0x9f,[1]))))))
  );
  const cluster = (data, time) => tag(0x1f43b675,join(tag(0xe7,uint(time)),data));

  function stopCapture() {
    const old = capture;
    capture = null;
    if (!old) return;
    for (const source of old.inputs.values()) source.disconnect();
    old.inputs.clear();
    old.tap?.port.close();
    old.tap?.disconnect();
    if (old.encoder && old.encoder.state !== 'closed') old.encoder.close();
    old.ctx?.close().catch(() => {});
  }
  function fail(owner) {
    if (capture !== owner) return;
    stopCapture();
    problem = 'Không thể lưu âm thanh tạm. Kiểm tra hỗ trợ WebCodecs Opus và quyền âm thanh.';
  }
  async function begin() {
    const c = capture = {inputs:new Map(), ready:false, blocks:[], silent:true, metadata:[]};
    try {
      if (!window.AudioEncoder || !window.MediaSource?.isTypeSupported(mime)) throw new Error();
      if (!queriedBattery && navigator.getBattery) {
        queriedBattery = true;
        navigator.getBattery().then(b => { battery=b; }).catch(() => {});
      }
      c.ctx = new AudioContext({sampleRate:48000});
      const config = {codec:'opus', sampleRate:48000, numberOfChannels:1, bitrate:32000,
        bitrateMode:'constant', opus:{frameDuration:20000}};
      await c.ctx.audioWorklet.addModule(new URL('catchup-pcm.js',document.baseURI));
      if (capture !== c) return;
      c.encoder = new AudioEncoder({
        error:() => fail(c),
        output:chunk => {
          if (capture !== c) return;
          const info = c.metadata.shift();
          if (!info || chunk.byteLength > 256) { fail(c); return; }
          const data = new Uint8Array(chunk.byteLength);
          chunk.copyTo(data);
          const offset = c.blocks.length * 20;
          if (!offset) c.time = info.time;
          c.blocks.push(tag(0xa3,join([0x81,offset>>8,offset&255,0x80],data)));
          c.silent &&= info.quiet;
          if (c.blocks.length === 50) {
            const page = {time:c.time, data:join(...c.blocks), quiet:c.silent};
            pages.push(page);
            bytes += page.data.byteLength;
            c.blocks = [];
            c.silent = true;
            expire();
            pump();
          }
        }
      });
      c.encoder.configure(config);
      c.tap = new AudioWorkletNode(c.ctx,'mmr-catchup',
        {numberOfOutputs:0,channelCount:1,channelCountMode:'explicit'});
      c.tap.port.onmessage = ({data:{samples,time}}) => {
        if (capture !== c) return;
        c.tap.port.postMessage(true);
        if (c.encoder.encodeQueueSize >= 30 || c.metadata.length > 45) {
          pressure = gap = true;
          return;
        }
        if (c.last != null && time - c.last > .21) gap = pressure = true;
        c.last = time;
        const base = Math.max(0,now()-100);
        for (let i=0; i<5; i++) {
          const frame = samples.subarray(960*i,960*(i+1));
          let energy = 0;
          for (const v of frame) energy += v*v;
          c.metadata.push({time:base+20*i,quiet:energy < 960*.0046*.0046});
          const input = new AudioData({format:'f32', sampleRate:48000, numberOfFrames:960,
            numberOfChannels:1, timestamp:Math.round(time*1e6)+i*20000, data:frame});
          try { c.encoder.encode(input); } catch (_) { fail(c); return; }
          finally { input.close(); }
        }
      };
      c.ready = true;
      attach(c,c.streams ?? []);
    } catch (_) { fail(c); }
  }
  function attach(c,streams) {
    c.streams = streams;
    if (!c.ready) return;
    const active = new Set(streams.filter(s => s.active));
    for (const [stream,source] of c.inputs) {
      if (!active.has(stream)) { source.disconnect(); c.inputs.delete(stream); }
    }
    for (const stream of active) {
      if (c.inputs.has(stream)) continue;
      const source = c.ctx.createMediaStreamSource(stream);
      source.connect(c.tap);
      c.inputs.set(stream,source);
    }
  }

  function stopPlayer() {
    const p = player;
    player = null;
    if (!p) return;
    p.audio.pause();
    p.audio.removeAttribute('src');
    p.audio.load();
    URL.revokeObjectURL(p.url);
  }
  function failPlayer(p) {
    if (p !== player) return;
    stopPlayer();
    problem = 'Trình duyệt không phát được âm thanh nghe bù.';
  }
  function pump() {
    const p = player;
    if (!p?.track || p.track.updating || p.finished) return;
    try {
      const at = p.audio.currentTime;
      if (p.track.buffered.length && at - p.track.buffered.start(0) > 12) {
        p.track.remove(0,at-3);
        return;
      }
      if (p.index > at + 6) return;
      while (true) {
        const page = pages.find(item => item.time + 1000 > p.from);
        if (!page) return;
        p.from = page.time + 1000;
        p.silent = page.quiet ? p.silent+1 : 0;
        if (p.trim && p.silent > 1) continue;
        p.timeline.set(p.index, page.time);
        p.timeline.delete(p.index-24);
        p.track.appendBuffer(cluster(page.data,1000*p.index++));
        return;
      }
    } catch (_) { failPlayer(p); }
  }
  function play(from,speed,volume,trim,speaker) {
    stopPlayer();
    if (!pages.length) return;
    const audio = new Audio(), source = new MediaSource();
    const p = player = {audio,source,url:URL.createObjectURL(source), from,
      trim, index:0, silent:0, timeline:new Map(), cursor:from};
    audio.src=p.url;
    audio.preservesPitch = true;
    audio.defaultPlaybackRate = audio.playbackRate = speed;
    audio.volume = volume;
    audio.onerror = () => failPlayer(p);
    source.addEventListener('sourceopen',() => {
      if (player !== p) return;
      try {
        p.track = source.addSourceBuffer(mime);
        p.track.addEventListener('updateend',pump);
        p.track.addEventListener('error',() => failPlayer(p));
        p.track.appendBuffer(header);
      } catch (_) { failPlayer(p); }
    }, {once:true});
    audio.addEventListener('loadedmetadata',() => {
      const first = p.timeline.get(0);
      if (first !== undefined && from > first) audio.currentTime=(from-first)/1000;
    });
    const output = speaker ? audio.setSinkId?.(speaker) : Promise.resolve();
    if (!output) { failPlayer(p); return; }
    output.then(() => {
      if (player === p) return audio.play();
    }).catch(() => failPlayer(p));
  }

  function sync(enabled, streams, volume) {
    expire();
    if (!enabled) stopCapture();
    else if (!capture && !problem) begin();
    if (capture) {
      try { attach(capture,streams); } catch (_) { fail(capture); }
    }
    const p = player;
    if (p) {
      p.audio.volume=volume;
      pump();
      const t = p.audio.currentTime, second = Math.floor(t);
      const base = p.timeline.get(second);
      if (base != null) p.cursor=Math.max(p.cursor,Math.floor(base+(t-second)*1000));
      // MSE may wait for the next cluster before it renders the last frames.
      // Switch at the live edge once less than one second remains.
      if (t > 0 && p.index-t < .95 && p.from >= end()) p.finished = true;
    }
    const status = {now:now(),first:pages[0]?.time??-1,end:end(),bytes,
      playing:!!player, cursor:p?.cursor, caught:!!p?.finished,
      batteryLow:battery?.charging===false && battery.level<=.15,
      suspended:capture?.ctx?.state==='suspended',gap,pressure,problem};
    problem = ''; gap = pressure = false;
    return JSON.stringify(status);
  }
  function reset() {
    stopPlayer();
    stopCapture();
    pages.length=0;
    bytes=0;
    gap=pressure=false;
    problem='';
  }
  document.addEventListener('pointerdown',() => {
    if (capture?.ctx?.state === 'suspended') capture.ctx.resume().catch(() => {});
  });
  document.addEventListener('visibilitychange',() => { if (document.hidden) stopPlayer(); });
  window.addEventListener('pagehide',reset);
  window.mmrCatchUp = {sync,play,stopPlayer,reset};
})();
