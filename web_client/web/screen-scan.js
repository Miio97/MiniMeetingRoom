(() => {
  'use strict';

  function address(raw) {
    let s = raw.trim();
    if (!/^(https?:\/\/|www\.)[^\s<>"'\\]+$/i.test(s)) return null;
    if (/^www\./i.test(s)) s = 'https://' + s;
    try {
      const url = new URL(s);
      return url.hostname && !url.username && !url.password ? url.href : null;
    } catch { return null; }
  }

  function decodeCode({text, position}, left, top) {
    const points = Object.values(position);
    const xs = points.map(p => p.x), ys = points.map(p => p.y);
    const x = Math.min(...xs), y = Math.min(...ys);
    const box = {x:x + left, y:y + top, w:Math.max(...xs)-x, h:Math.max(...ys)-y};
    let kind = 'QR', value = text;
    if (/^WIFI:/i.test(text)) {
      kind = 'Wi-Fi';
      const fields = {};
      for (const m of text.slice(5).matchAll(/(?:^|;)([STP]):((?:\\.|[^;\\])*)/gi)) {
        fields[m[1].toUpperCase()] = m[2].replace(/\\(.)/g, '$1');
      }
      value = 'SSID: ' + (fields.S || '') + '\nBảo mật: ' + (fields.T || '') + '\nMật khẩu: ' + (fields.P || '');
    } else if (/^(BEGIN:VCARD|MECARD:)/i.test(text)) kind = 'Liên hệ';
    else if (/^(?:mailto:)?[\w.+-]+@[\w.-]+\.[a-z]{2,}(?:\?.*)?$/i.test(text)) {
      kind = 'Email';
      value = text.replace(/^mailto:/i, '').split('?')[0];
    } else if (/^(?:tel:)?\+?[\d ()-]{9,20}$/i.test(text)) {
      kind = 'Điện thoại';
      value = text.replace(/^tel:/i, '');
    } else if (address(text)) kind = 'Website';
    return {kind, value, box};
  }

  // Keep coordinates in original frame pixels, even when scanning a crop or resizing the dialog.
  function decodeText(tsv, left, top) {
    let text = '', line = '', last = 0, origin = Infinity;
    const words = [], hits = [];
    for (const row of tsv.split('\n')) {
      if (!row.startsWith('5\t')) continue;
      const f = row.split('\t'), word = f[11]?.trim();
      if (!word) continue;
      const [x,y,w,h] = f.slice(6,10).map(Number);
      const key = f.slice(2,5).join('/');
      const unit = Math.max(1, Math.floor(w / word.length));
      if (key !== line) {
        origin = Math.min(origin, x);
        if (text) text += '\n';
        text += ' '.repeat(Math.min(40, (x-origin)/unit));
        line = key;
      } else text += ' '.repeat(Math.max(1, Math.min(24,(x-last)/unit)));
      words.push({x:x+left, y:y+top, w,h, start:text.length, end:text.length+word.length});
      text += word;
      last = x+w;
    }
    const token = /(https?:\/\/[^\s<>"']+|www\.[^\s<>"']+)|([\w.+-]+@[\w.-]+\.[a-z]{2,})|(\b(?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?\b)|(\+?\d(?:[ .()-]*\d){8,14}\b)|(?:mã (?:lớp|phòng|tham gia)|class code|join code)\s*[:#-]?\s*([\w-]{4,40})/gi;
    const types = ['Website','Email','IP','Điện thoại','Mã tham gia'];
    for (const m of text.matchAll(token)) {
      const i = m.slice(1).findIndex(Boolean);
      const value = m[i+1].replace(/[.,;!]+$/, '');
      const start = m.index + m[0].length - m[i+1].length;
      hits.push({kind:types[i], value, start, end:start+value.length});
      if (hits.length >= 256) break;
    }
    const code = /^(?:[ \t]*(?:#include|import |(?:public |private |static |void |int |def |const |function |class |let |var )\w+)|.*[;{}][ \t]*$)/m.exec(text);
    if (code) hits.push({kind:'Mã lập trình', value:text.slice(code.index), start:code.index, end:text.length});
    return {text, words, hits};
  }

  let active, ocr, expiry;
  function release() {
    clearTimeout(expiry);
    ocr?.terminate();
    ocr = null;
  }
  function reset() {
    active?.();
    release();
  }
  document.addEventListener('visibilitychange', () => { if (document.hidden) reset(); });
  window.addEventListener('pagehide', reset);

  function open(video, dark, local) {
    if (active || document.hidden) return false;
    const stream = video.srcObject;
    const track = stream?.getVideoTracks()[0];
    const valid = () => track && video.srcObject === stream && stream.getVideoTracks()[0] === track &&
      track.readyState === 'live' && track.enabled && !track.muted && stream.active;
    const frozen = document.createElement('canvas');
    function capture() {
      if (!valid() || video.readyState < 2 || !video.videoWidth || !video.videoHeight ||
          video.videoWidth * video.videoHeight > 33177600) return false;
      frozen.width = video.videoWidth;
      frozen.height = video.videoHeight;
      frozen.getContext('2d', {willReadFrequently:true}).drawImage(video, 0, 0);
      return true;
    }
    if (!capture()) return false;
    const dialog = document.createElement('dialog');
    dialog.className = 'mmr-scan' + (dark ? ' dark' : '');
    dialog.setAttribute('aria-label', 'Quét nội dung màn hình chia sẻ');
    dialog.innerHTML = `
      <header><strong>Quét nội dung</strong><button class="close" aria-label="Đóng">✕</button></header>
      <div class="tools">
        <button class="qr primary">Quét mã QR</button><button class="ocr">Nhận diện văn bản</button>
        <button class="crop" aria-pressed="false" disabled>Chọn vùng</button><button class="retry" disabled>Quét lại</button>
      </div>
      <p class="privacy">Nếu bạn đang chia sẻ cả màn hình, người khác có thể thấy kết quả.</p>
      <div class="body">
        <div class="photo"><canvas aria-label="Ảnh chụp từ nội dung chia sẻ"></canvas></div>
        <aside>
          <div class="status" role="status">Chọn chế độ quét</div>
          <div class="results"></div>
          <textarea aria-label="Nội dung đã nhận diện" autocomplete="off" spellcheck="false" autocorrect="off" readonly></textarea>
          <div class="tools">
            <button class="copy primary" disabled>Sao chép</button><button class="open" hidden>Mở liên kết</button>
            <button class="all" hidden>Toàn văn</button>
          </div>
        </aside>
      </div>`;
    const find = selector => dialog.querySelector(selector);
    const canvas = find('canvas'), ctx = canvas.getContext('2d');
    const status = find('.status'), list = find('.results'), output = find('textarea');
    const qr = find('.qr'), ocrButton = find('.ocr'), crop = find('.crop'), retry = find('.retry');
    const copy = find('.copy'), link = find('.open'), all = find('.all');
    find('.privacy').hidden = !local;
    let result, selected, mode, drag, job, timeout, watch;
    function close() {
      if (active !== close) return;
      active = null;
      clearInterval(watch);
      clearTimeout(timeout);
      track.removeEventListener('ended', close);
      if (job === ocr) release();
      else job?.terminate();
      job = result = selected = drag = null;
      output.value = '';
      list.replaceChildren();
      frozen.width = canvas.width = 0;
      dialog.close();
      dialog.remove();
    }
    function current() {
      if (active !== close) return false;
      if (valid()) return true;
      close();
      return false;
    }

    function paint() {
      if (!frozen.width) return;
      if (canvas.width !== frozen.width || canvas.height !== frozen.height) {
        canvas.width = frozen.width;
        canvas.height = frozen.height;
      }
      ctx.drawImage(frozen, 0, 0);
      if (!result) return;
      if (mode) {
        const size = Math.max(20, Math.round(canvas.width/36));
        ctx.lineWidth = Math.max(3,size/9);
        ctx.font = 'bold ' + (size*.68) + 'px sans-serif';
        result.hits.forEach((hit,i) => {
          const {x,y,w,h} = hit.box;
          ctx.strokeStyle = selected === hit ? '#ff9b31' : '#00abed';
          ctx.strokeRect(x,y,w,h);
          ctx.fillStyle = '#5141bf';
          ctx.fillRect(x,y,size,size);
          ctx.fillStyle = '#fff';
          ctx.fillText(i+1,x+3,y+size*.77,size-5);
        });
      } else {
        const start = selected?.start ?? output.selectionStart;
        const end = selected?.end ?? output.selectionEnd;
        for (const word of result.words) {
          const marked = end>start && word.end>start && word.start<end;
          ctx.fillStyle = marked ? '#4089ff80' : '#4089ff18';
          ctx.fillRect(word.x,word.y,word.w,word.h);
        }
      }
    }
    function actions() {
      copy.disabled = !output.value.trim();
      link.hidden = !address(output.value);
    }
    function show(hit) {
      selected = hit;
      output.value = hit ? hit.value : result.text;
      output.readOnly = false;
      output.wrap = hit?.kind === 'Mã lập trình' ? 'off' : 'soft';
      output.setSelectionRange(0,0);
      Array.from(list.children).forEach((button,i) =>
        button.setAttribute('aria-pressed', String(hit === result.hits[i])));
      actions();
      paint();
    }
    function finish(data, x, y) {
      if (!current()) return;
      clearTimeout(timeout);
      job.onmessage = job.onerror = null;
      if (mode) job.terminate();
      else if (data == null) release();
      else expiry = setTimeout(release,60000);
      job = null;
      qr.disabled = ocrButton.disabled = crop.disabled = retry.disabled = false;
      if (data == null) {
        status.textContent = 'Không thể quét. Hãy kiểm tra gói nhận diện.';
        return;
      }
      result = mode ? {hits:data.map(c => decodeCode(c,x,y))} : decodeText(data,x,y);
      result.hits.forEach((hit,i) => {
        const button = document.createElement('button');
        const preview = hit.kind === 'Wi-Fi' ? 'Chọn để xem' : hit.value.slice(0,80);
        button.textContent = (mode ? (i+1) + '. ' : '') + hit.kind + ' · ' + preview;
        button.onclick = () => show(hit);
        list.append(button);
      });
      status.textContent = mode ? result.hits.length + ' mã QR' : 'Chọn chữ trên ảnh hoặc sửa kết quả.';
      if (!result.hits.length && !result.text) {
        status.textContent = 'Không đọc được. Chọn vùng rõ hơn hoặc quét lại.';
      } else if (!mode) {
        all.hidden = false;
        show(null);
      } else if (result.hits.length === 1 && result.hits[0].kind !== 'Wi-Fi') show(result.hits[0]);
      paint();
    }
    function scan(isQr, area) {
      if (job || !current()) return;
      mode = isQr;
      result = selected = drag = null;
      output.value = '';
      output.readOnly = true;
      list.replaceChildren();
      actions();
      crop.setAttribute('aria-pressed','false');
      qr.disabled = ocrButton.disabled = crop.disabled = retry.disabled = all.hidden = true;
      status.textContent = mode ? 'Đang đọc mã QR…' : 'Đang nhận diện chữ…';
      paint();
      const {x,y,w,h} = area || {x:0,y:0,w:frozen.width,h:frozen.height};
      try {
        const image = frozen.getContext('2d').getImageData(x,y,w,h);
        if (!mode) clearTimeout(expiry);
        const create = () => new Worker(new URL('scan-worker.js',document.baseURI));
        job = mode ? create() : (ocr ??= create());
        job.onmessage = event => finish(event.data,x,y);
        job.onerror = () => finish(null,x,y);
        timeout = setTimeout(() => finish(null,x,y),60000);
        job.postMessage({qr:mode,image},[image.data.buffer]);
      } catch {
        if (job) finish(null,x,y);
        else {
          if (!mode) release();
          qr.disabled = ocrButton.disabled = crop.disabled = retry.disabled = false;
          status.textContent = 'Không thể đọc khung hình này.';
        }
      }
    }

    const point = event => {
      const r = canvas.getBoundingClientRect();
      return {x:Math.round(Math.max(0,Math.min(1,(event.clientX-r.left)/r.width))*canvas.width),
              y:Math.round(Math.max(0,Math.min(1,(event.clientY-r.top)/r.height))*canvas.height)};
    };
    canvas.onpointerdown = e => {
      if (job || mode == null || e.button !== 0 || !e.isPrimary) return;
      canvas.setPointerCapture(e.pointerId);
      drag = point(e);
    };
    canvas.onpointermove = e => {
      if (!drag) return;
      paint();
      const p = point(e);
      ctx.strokeStyle = '#00abed';
      ctx.lineWidth = Math.max(2,canvas.width/420);
      ctx.strokeRect(drag.x,drag.y,p.x-drag.x,p.y-drag.y);
    };
    canvas.onpointercancel = () => { drag = null; paint(); };
    canvas.onpointerup = e => {
      if (!drag) return;
      const p = point(e), x=Math.min(drag.x,p.x), y=Math.min(drag.y,p.y);
      const w=Math.abs(p.x-drag.x), h=Math.abs(p.y-drag.y);
      drag = null;
      paint();
      if (crop.ariaPressed === 'true') {
        if (w<10 || h<10) status.textContent = 'Kéo để khoanh vùng lớn hơn.';
        else scan(mode,{x,y,w,h});
        return;
      }
      if (!result) return;
      const overlaps = b => b.x<=x+w && b.x+b.w>=x && b.y<=y+h && b.y+b.h>=y;
      if (mode) {
        const i = result.hits.findIndex(hit => overlaps(hit.box));
        if (i >= 0) {
          list.children[i].click();
          list.children[i].scrollIntoView({block:'nearest'});
        }
      } else {
        const words = result.words.filter(overlaps);
        if (!words.length) return;
        show(null);
        output.focus();
        output.setSelectionRange(words[0].start,words[words.length-1].end);
        paint();
      }
    };
    qr.onclick = () => scan(true);
    ocrButton.onclick = () => scan(false);
    retry.onclick = () => {
      if (current() && capture()) scan(mode);
      else status.textContent = 'Chưa có hình ảnh mới.';
    };
    crop.onclick = () => crop.setAttribute('aria-pressed', String(crop.ariaPressed !== 'true'));
    all.onclick = () => show(null);
    output.oninput = actions;
    output.onselect = output.onkeyup = output.onpointerup = () => { if (!mode && result) paint(); };
    copy.onclick = async () => {
      if (!current()) return;
      try {
        await navigator.clipboard.writeText(output.value.slice(output.selectionStart,output.selectionEnd) || output.value);
        status.textContent = 'Đã sao chép';
      } catch {
        status.textContent = 'Không sao chép được. Hãy chọn chữ và sao chép thủ công.';
      }
    };
    link.onclick = () => {
      const url = address(output.value);
      if (url && current()) window.open(url, '_blank', 'noopener,noreferrer');
    };
    find('.close').onclick = dialog.oncancel = close;
    dialog.onkeydown = event => event.stopPropagation();
    active = close;
    track.addEventListener('ended', close);
    watch = setInterval(current,250);
    document.body.append(dialog);
    dialog.showModal();
    paint();
    return true;
  }
  window.mmrScan = {open, reset};
})();
