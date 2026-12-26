(() => {
  'use strict';
  const url = path => new URL(path, document.baseURI).href;
  const raw = new WeakMap();
  let local, request = 0, vision, error = '', speech, loadingScript;
  let icon, title, lastNotice;
  function badge(enabled) {
    if (enabled && !icon) {
      const link = document.querySelector('link[rel="icon"]');
      icon = {link, href: link.href, type: link.type};
      title = document.title;
      document.title = '🔴 ' + title;
      link.type = 'image/svg+xml';
      link.href = 'data:image/svg+xml,' + encodeURIComponent(
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><circle cx="15" cy="17" r="14" fill="#16735b"/><circle cx="24" cy="8" r="8" stroke="white" stroke-width="2" fill="red"/></svg>');
    } else if (!enabled && icon) {
      icon.link.type = icon.type;
      icon.link.href = icon.href;
      if (document.title.startsWith('🔴 ')) document.title = title;
      icon = null;
    }
  }
  function notice(room, detail, mention, desktop) {
    if (!document.hidden) return;
    if (mention) badge(true);
    try {
      if (desktop && Notification.permission === 'granted') {
        lastNotice?.close();
        lastNotice = new Notification(room, {body: detail});
        lastNotice.onclick = () => { window.focus(); lastNotice?.close(); };
      }
    } catch (_) { /* The tab and the in-app prompt are still available. */ }
  }
  function stopVision() {
    if (!vision) return;
    clearInterval(vision.timer);
    vision.worker.terminate();
    vision.video.srcObject = null;
    vision = null;
  }
  function stopLocal() {
    ++request;
    if (local) {
      stopVision();
      local.getTracks().forEach(t => t.stop());
      local = null;
    }
  }
  async function startLocal(id) {
    if (local || document.hidden) return false;
    const current = ++request;
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: false, video: {width: 480, frameRate: 10, ...(id ? {deviceId: {exact: id}} : {})}
    });
    if (document.hidden || current !== request) {
      stream.getTracks().forEach(t => t.stop());
      return false;
    }
    local = stream;
    local.getVideoTracks()[0].onended = () => { if (local === stream) stopLocal(); };
    return true;
  }
  function observe(stream, facial, hands) {
    if (vision && (stream !== vision.stream || facial !== vision.facial || hands !== vision.hands)) stopVision();
    if (!stream || (!facial && !hands) || document.hidden || vision) return;
    const video = document.createElement('video');
    video.muted = video.playsInline = true;
    video.srcObject = stream;
    const worker = new Worker(url('effects/vision-worker.js'));
    const v = vision = {video, stream, worker, facial, hands, last: -1, busy: false, time: performance.now()};
    function fail() {
      if (vision !== v || v.failed) return;
      error = 'Không thể nhận diện camera. Kiểm tra gói MediaPipe.';
      v.failed = true;
      clearInterval(v.timer);
      worker.terminate();
      video.srcObject = null;
      if (local) stopLocal();
    }
    worker.onmessage = ({data}) => {
      if (v !== vision || v.failed) return;
      if (data.error) return fail();
      v.busy = false;
      v.frame = {...data, time: Math.floor(v.time)};
    };
    worker.onerror = fail;
    video.play().catch(fail);
    v.timer = setInterval(async () => {
      if (performance.now() - v.time > 10000) return fail();
      if (v.busy || video.readyState < 2 || video.currentTime === v.last) return;
      v.busy = true;
      v.time = performance.now();
      v.last = video.currentTime;
      try {
        const image = await createImageBitmap(video, {resizeWidth: Math.min(video.videoWidth, 480)});
        if (vision !== v || v.failed) { image.close(); return; }
        worker.postMessage({image, facial, hands, assistant:true}, [image]);
      } catch (_) { fail(); }
    }, 160);
  }
  const scriptUrl = url('assistant-assets/vosk.js');
  const modelUrl = url('assistant-assets/model.tar.gz');
  let warming;
  function prepareVoice() {
    // Warm the versioned HTTP cache only. No worker, audio context or microphone.
    warming ??= Promise.all([scriptUrl, modelUrl].map(async asset => {
      const response = await fetch(asset, {priority: 'low'});
      if (!response.ok) throw new Error('Voice asset unavailable');
      await response.body.pipeTo(new WritableStream());
    })).catch(() => { warming = null; });
  }
  function loadScript() {
    if (window.Vosk) return Promise.resolve();
    return loadingScript ??= new Promise((resolve, reject) => {
      const tag = document.createElement('script');
      tag.src = scriptUrl;
      tag.onload = resolve;
      tag.onerror = () => { loadingScript = null; tag.remove(); reject(); };
      document.head.append(tag);
    });
  }
  function detach(input) {
    input.source.disconnect();
    input.tap.disconnect();
    input.tap.port.close();
    input.recognizer?.remove();
  }
  function stopVoice() {
    const owner = speech;
    speech = null;
    if (!owner) return;
    for (const input of owner.inputs.values()) detach(input);
    owner.inputs.clear();
    owner.model?.terminate();
    owner.context?.close().catch(() => {});
    clearTimeout(owner.timeout);
  }
  function failVoice(owner) {
    if (owner !== speech || owner.failed) return;
    stopVoice();
    speech = {failed:true, inputs:new Map()};
    error = 'Không dùng được nhận diện giọng nói. Kiểm tra gói Vosk và quyền âm thanh.';
  }
  async function voice() {
    const owner = speech = {inputs:new Map(), lines:[]};
    try {
      owner.context = new AudioContext({sampleRate:16000});
      await Promise.all([loadScript(), owner.context.audioWorklet.addModule(url('assistant-pcm.js'))]);
      if (speech !== owner) return;
      const model = owner.model = new Vosk.Model(modelUrl, -1);
      owner.timeout = setTimeout(() => failVoice(owner), 90000);
      model.on('error', () => failVoice(owner));
      model.on('load', message => {
        if (!message.result) return failVoice(owner);
        clearTimeout(owner.timeout);
        owner.ready = true;
      });
    } catch (_) { failVoice(owner); }
  }
  function attach(owner, stream, own) {
    const ctx = owner.context;
    const source = ctx.createMediaStreamSource(stream);
    const tap = new AudioWorkletNode(ctx, 'mmr-assistant', {numberOfOutputs:0});
    const input = {source, tap, own, unprocessed:0, last:0};
    owner.inputs.set(stream, input);
    tap.port.onmessage = ({data}) => {
      if (owner !== speech || !owner.inputs.has(stream)) return;
      tap.port.postMessage(true);
      const now = performance.now();
      if (data.some(x => Math.abs(x) > .015)) input.last = now;
      else if (!input.last || now - input.last > 1200) return;
      if (!input.recognizer) {
        // Limit native decoders, not the number of people who can speak in a meeting.
        const others = [...owner.inputs.values()].filter(i => i.recognizer && !i.own);
        if (!own && others.length >= 2) {
          const idle = others.find(i => now - i.last > 1200);
          if (!idle) return;
          idle.recognizer.remove();
          idle.recognizer = null;
          idle.unprocessed = 0;
        }
        const recognizer = input.recognizer = new owner.model.KaldiRecognizer(ctx.sampleRate);
        const result = msg => {
          if (owner !== speech || input.recognizer !== recognizer || !owner.inputs.has(stream)) return;
          input.unprocessed = Math.max(0, input.unprocessed - 1);
          const text = msg.result?.text || msg.result?.partial;
          if (text && input.previous !== text) {
            owner.lines.push({own, text});
            if (owner.lines.length > 8) owner.lines.shift();
          }
          input.previous = msg.event === 'result' ? '' : text;
        };
        recognizer.on('partialresult', result);
        recognizer.on('result', result);
        recognizer.on('error', () => failVoice(owner));
      }
      if (input.unprocessed >= 4) return;
      input.unprocessed++;
      input.recognizer.acceptWaveformFloat(data, ctx.sampleRate);
    };
    source.connect(tap);
  }
  function sync(camera, facial, hands, listen, mic, streams) {
    if ((camera || !hands) && local) stopLocal();
    observe(raw.get(camera) ?? camera ?? local, facial, hands);
    if (!listen && speech) stopVoice();
    if (listen && !speech) voice();
    const owner = speech;
    if (owner?.ready) {
      try {
        const active = new Set(streams);
        if (mic) active.add(mic);
        for (const [stream, input] of owner.inputs) {
          if (!active.has(stream)) {
            owner.inputs.delete(stream);
            detach(input);
          }
        }
        for (const stream of active) {
          if (stream.active && !owner.inputs.has(stream)) attach(owner, stream, stream === mic);
        }
      } catch (_) { failVoice(owner); }
    }
    const result = {local:!!local, frame:vision?.frame, now:Math.floor(performance.now()), error,
      voice:owner?.failed ? 'error' : !owner ? '' : !owner.ready ? 'loading' :
        owner.context.state === 'running' ? 'ready' : 'suspended',
      lines:owner?.lines?.splice(0)};
    error = '';
    return JSON.stringify(result);
  }
  function reset() {
    stopLocal();
    stopVision();
    stopVoice();
    lastNotice?.close();
    error = '';
    badge(false);
  }
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) { stopLocal(); stopVision(); }
    else { badge(false); lastNotice?.close(); }
  });
  document.addEventListener('pointerdown', () => {
    if (speech?.context?.state === 'suspended') speech.context.resume().catch(() => {});
  });
  window.addEventListener('pagehide', reset);
  window.mmrAssistant = {sync, notice, startLocal, stopLocal, reset, prepareVoice,
    camera:(output, input) => raw.set(output, input)};
})();
