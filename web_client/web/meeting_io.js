// Native browser operations that need disk-backed Blobs, WebRTC or an OPFS worker.
(() => {
  const chunkSize = 16384;
  let database;
  function cacheDb() {
    if (!database)
      database = new Promise((resolve, reject) => {
        const request = indexedDB.open("minimeeting-lobby", 1);
        request.onupgradeneeded = () =>
          request.result.createObjectStore("entries");
        request.onsuccess = () => resolve(request.result);
        request.onerror = () => reject(request.error);
      }).catch((error) => {
        database = null;
        throw error;
      });
    return database;
  }
  window.mmrCache = async (key, json) => {
    const db = await cacheDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(
        "entries",
        json == null ? "readonly" : "readwrite",
      );
      const store = tx.objectStore("entries");
      const request = json == null ? store.get(key) : store.put(json, key);
      tx.oncomplete = () =>
        resolve(json == null ? (request.result ?? null) : null);
      tx.onabort = tx.onerror = () => reject(tx.error);
    });
  };
  window.mmrPartial = async (key) => {
    const worker = new Worker(new URL("file_worker.js", document.baseURI));
    function call(op, values = {}) {
      return new Promise((resolve, reject) => {
        worker.onmessage = ({ data }) =>
          data.error ? reject(Error(data.error)) : resolve(data.value);
        worker.onerror = () =>
          reject(Error("Không mở được tệp tải dở trên thiết bị."));
        worker.postMessage({ op, ...values });
      });
    }
    try {
      return {
        size: await call("open", { key }),
        read: (offset, length) => call("read", { offset, length }),
        write: (offset, bytes) => call("write", { offset, bytes }),
        reset: () => call("reset"),
        async save(name) {
          const blob = await call("save");
          const url = URL.createObjectURL(blob);
          const link = document.createElement("a");
          link.href = url;
          link.download = name;
          link.click();
          setTimeout(() => URL.revokeObjectURL(url), 60000);
        },
        close: () => worker.terminate(),
      };
    } catch (error) {
      worker.terminate();
      throw error;
    }
  };
  window.mmrUpload = async (url, headers, file, frames, offset) => {
    const parts = [frames[0]];
    for (let i = 1; i < frames.length - 1; i++) {
      const end = Math.min(offset + 65536, file.size);
      parts.push(frames[i], file.slice(offset, end));
      offset = end;
    }
    parts.push(frames.at(-1));
    const response = await fetch(url, {
      method: "POST",
      headers,
      body: new Blob(parts),
      signal: AbortSignal.timeout(180000),
    });
    if (!response.ok) throw Error("HTTP " + response.status);
    return response.arrayBuffer();
  };
  function deadline(work, ms = 20000) {
    let timer;
    return Promise.race([
      work,
      new Promise((_, reject) => {
        timer = setTimeout(
          () => reject(Error("Không kết nối trực tiếp được với người gửi.")),
          ms,
        );
      }),
    ]).finally(() => clearTimeout(timer));
  }
  async function description(pc, offer, file = false) {
    await pc.setLocalDescription(
      offer ? await pc.createOffer() : await pc.createAnswer(),
    );
    if (pc.iceGatheringState !== "complete") {
      await deadline(
        new Promise((resolve) => {
          pc.onicegatheringstatechange = () => {
            if (pc.iceGatheringState === "complete") resolve();
          };
          pc.onicegatheringstatechange();
        }),
        file ? 3000 : 12000,
      ).catch((error) => {
        if (!file || !pc.localDescription.sdp.includes("a=candidate:")) throw error;
      });
    }
    return pc.localDescription.sdp;
  }
  // Samples on the publisher, so bitrate limits directly reduce the SFU ingress.
  let cameraPolicy = { bps: 2500000, fps: 30, scale: 1 };
  window.mmrCameraPolicy = (kbps, fps, height) => {
    cameraPolicy = { bps: kbps * 1000, fps, scale: Math.max(1, 720 / height) };
  };
  window.mmrAddVideo = (pc, track, stream, screen) => {
    const profiles = screen
      ? [
          { fps: 10, scale: 4, bps: 200000 },
          { fps: 15, scale: 2, bps: 600000 },
          { fps: 24, scale: 1, bps: 2500000 },
        ]
      : [
          { fps: 15, scale: 4, bps: 200000 },
          { fps: 24, scale: 2, bps: 600000 },
          { fps: 30, scale: 1, bps: 2500000 },
        ];
    const encodings = profiles.map((p, i) => ({
      rid: ["low", "mid", "high"][i],
      active: i === 0,
      maxBitrate: screen ? p.bps : Math.min(p.bps, cameraPolicy.bps),
      maxFramerate: screen ? profiles[2].fps : Math.min(profiles[2].fps, cameraPolicy.fps),
      scaleResolutionDownBy: screen ? p.scale : Math.max(p.scale, cameraPolicy.scale),
    }));
    try {
      const transceiver = pc.addTransceiver(track, {
        direction: "sendonly",
        streams: [stream],
        sendEncodings: encodings,
      });
      const vp8 = RTCRtpSender.getCapabilities("video").codecs.filter(
        (c) => c.mimeType.toLowerCase() === "video/vp8",
      );
      if (vp8.length && transceiver.setCodecPreferences)
        transceiver.setCodecPreferences(vp8);
      return transceiver.sender.getParameters().encodings?.length === 3;
    } catch (error) {
      if (pc.getSenders().length) throw error;
      pc.addTrack(track, stream);
      return false;
    }
  };
  window.mmrSetDemand = async (pc, layers) => {
    const promoted =
      layers.includes("high") && !(pc._mmrDemand ?? []).includes("high");
    pc._mmrDemand = layers;
    if (promoted) pc._mmrPromote?.();
    if (pc._mmrApply) await pc._mmrApply();
  };
  window.mmrSpeech = (pc, send) => {
    let busy = false,
      last = false,
      lastSent = 0;
    const timer = setInterval(async () => {
      if (busy) return;
      busy = true;
      try {
        const stats = await pc.getStats();
        let level = 0;
        stats.forEach((s) => {
          if (s.type === "media-source" && s.kind === "audio")
            level = Math.max(level, s.audioLevel ?? 0);
        });
        const speaking = level >= 0.025;
        if (speaking !== last || (speaking && Date.now() - lastSent >= 500)) {
          last = speaking;
          lastSent = Date.now();
          await send(speaking ? level : 0);
        }
      } catch (_) {
      } finally {
        busy = false;
      }
    }, 200);
    return () => {
      clearInterval(timer);
      send(0).catch(() => {});
    };
  };
  window.mmrUsesTurn = async pc => {
    const stats = await pc.getStats();
    for (const row of stats.values()) {
      if (row.type !== "transport" || !row.selectedCandidatePairId) continue;
      const pair = stats.get(row.selectedCandidatePairId);
      if (pair && [pair.localCandidateId, pair.remoteCandidateId]
          .some(id => stats.get(id)?.candidateType === "relay")) return true;
    }
    return false;
  };
  window.mmrTurnLimit = async pc => {
    pc._mmrTurn = true;
    await pc._mmrApply?.();
    for (const sender of pc.getSenders()) {
      if (sender.track?.kind !== "audio") continue;
      const p = sender.getParameters();
      if (!p.encodings?.length) continue;
      for (const e of p.encodings) e.maxBitrate = Math.min(e.maxBitrate ?? 48000, 48000);
      await sender.setParameters(p);
    }
  };
  window.mmrCameraLimit = (pc, limit) => {
    if (pc._mmrLimit === limit) return;
    pc._mmrLimit = limit;
    pc._mmrApply?.().catch(() => {});
  };
  window.mmrReceiveQuality = (pc, ceiling, choose, screen = false) => {
    let layer = ceiling,
      waitingForScreen = screen,
      screenRetries = 0,
      healthySince = 0,
      busy = false,
      last = 0,
      previous = new Map(),
      stopped = false,
      promotedUntil = Date.now() + 3000;
    const timer = setInterval(async () => {
      if (stopped || busy || ceiling === "low") return;
      busy = true;
      try {
        const stats = await pc.getStats();
        if (stopped || Date.now() < promotedUntil) return;
        let rtt = null,
          lost = 0,
          received = 0,
          measured = false;
        stats.forEach((s) => {
          if (
            s.type === "candidate-pair" &&
            s.nominated &&
            s.state === "succeeded"
          )
            rtt = s.currentRoundTripTime;
          if (s.type === "inbound-rtp" && s.kind === "video") {
            if ((s.framesDecoded ?? s.framesReceived) > 0) waitingForScreen = false;
            const old = previous.get(s.id);
            if (old) {
              const dl = s.packetsLost - old.lost,
                dr = s.packetsReceived - old.received;
              if (dl >= 0 && dr >= 0 && dl + dr > 0) {
                lost += dl;
                received += dr;
                measured = true;
              }
            }
            previous.set(s.id, {
              lost: s.packetsLost,
              received: s.packetsReceived,
            });
          }
        });
        const loss = measured ? lost / (lost + received) : null,
          now = Date.now();
        // A connected transport may have no RTP for the requested screen RID.
        // Switch once to low, then request a keyframe if still waiting. After
        // the first decode, static slides must not trigger the startup fallback.
        if (waitingForScreen) {
          if (pc.connectionState !== "connected" || screenRetries >= 2 ||
              (screenRetries && now - last < 8000)) return;
          last = now;
          screenRetries++;
          await choose("low");
          layer = "low";
          return;
        }
        if (!Number.isFinite(rtt) && loss === null) return;
        const poor = rtt > 0.4 || loss > 0.04,
          severe = rtt > 0.8 || loss > 0.1;
        const healthy =
          !poor &&
          (rtt === null || rtt < 0.2) &&
          (loss === null || loss < 0.02);
        if (!healthy) healthySince = 0;
        else if (!healthySince) healthySince = now;
        if (now - last < 5000) return;
        const next = severe
          ? "low"
          : poor
            ? "mid"
            : healthySince && now - healthySince >= 8000
              ? ceiling
              : layer;
        if (next !== layer) {
          await choose(next);
          layer = next;
          last = now;
          healthySince = 0;
        }
      } catch (_) {
        /* Retain the last working layer when stats or signaling are unavailable. */
      } finally {
        busy = false;
      }
    }, 2000);
    return () => {
      stopped = true;
      clearInterval(timer);
    };
  };
  window.mmrAutoVideo = (pc, report, screen = false) => {
    const profiles = [
      { bitrate: 200000, fps: 15, scale: 4 },
      { bitrate: 600000, fps: 24, scale: 2 },
      { bitrate: 2500000, fps: 30, scale: 1 },
    ];
    let level = 2,
      good = 0,
      bad = 0,
      previous = new Map(),
      stopped = false,
      busy = false,
      lastChange = 0;
    let applying = Promise.resolve();
    function apply() {
      const next = applying.then(applyParameters);
      applying = next.catch(() => {});
      return next;
    }
    async function applyParameters() {
      if (stopped) return;
      const sender = pc.getSenders().find((s) => s.track?.kind === "video");
      if (!sender) return;
      const p = sender.getParameters();
      if (!p.encodings?.length) return;
      p.degradationPreference = "maintain-resolution";
      const ceiling = Math.min(level, pc._mmrLimit ?? 2);
      const requested = pc._mmrDemand ?? ["low"];
      const rate = p.encodings.length === 1 || requested.includes("high")
        ? ceiling : Math.min(ceiling, requested.includes("mid") ? 1 : 0);
      for (const e of p.encodings) {
        const index = ["low", "mid", "high"].indexOf(e.rid);
        const quality = index >= 0 ? Math.min(index, ceiling) : ceiling;
        e.active = index < 0 || (pc._mmrDemand ?? ["low"]).includes(e.rid);
        e.maxBitrate = profiles[quality].bitrate;
        e.maxFramerate = screen ? [10, 15, 24][rate] : profiles[rate].fps;
        e.scaleResolutionDownBy = profiles[quality].scale;
        if (!screen) {
          e.maxBitrate = Math.min(e.maxBitrate, cameraPolicy.bps);
          e.maxFramerate = Math.min(e.maxFramerate, cameraPolicy.fps);
          e.scaleResolutionDownBy = Math.max(e.scaleResolutionDownBy, cameraPolicy.scale);
          if (pc._mmrTurn) {
            e.maxBitrate = Math.min(e.maxBitrate, 1500000);
            e.maxFramerate = Math.min(e.maxFramerate, 24);
            const size = sender.track.getSettings();
            e.scaleResolutionDownBy = Math.max(e.scaleResolutionDownBy,
              (size.width || 0) / 1280, (size.height || 0) / 720);
          }
        }
      }
      await sender.setParameters(p);
    }
    pc._mmrApply = apply;
    pc._mmrPromote = () => {
      level = 2;
      bad = good = 0;
      previous.clear();
      lastChange = Date.now();
    };
    apply().catch(() => {});
    const timer = setInterval(async () => {
      if (stopped || busy) return;
      busy = true;
      try {
        const stats = await pc.getStats();
        if (stopped) return;
        const outgoing = [],
          remotes = new Map();
        let rtt = null;
        stats.forEach((s) => {
          if (
            s.type === "outbound-rtp" &&
            s.kind === "video" &&
            !s.isRemote &&
            s.active !== false
          )
            outgoing.push(s);
          if (s.type === "remote-inbound-rtp" && s.kind === "video") {
            remotes.set(s.id, s);
            if (s.localId) remotes.set(s.localId, s);
          }
          if (
            s.type === "candidate-pair" &&
            s.state === "succeeded" &&
            s.nominated
          )
            rtt = s.currentRoundTripTime;
        });
        if (!outgoing.length) return;
        let bitrate = 0,
          measuredBytes = false,
          lost = 0,
          received = 0,
          measuredLoss = false;
        const current = new Map();
        for (const out of outgoing) {
          const remote = remotes.get(out.remoteId) ?? remotes.get(out.id);
          const sample = {
            timestamp: out.timestamp,
            bytes: out.bytesSent,
            lost: remote?.packetsLost,
            received: remote?.packetsReceived,
          };
          const before = previous.get(out.id);
          current.set(out.id, sample);
          if (!before) continue;
          const elapsed = (sample.timestamp - before.timestamp) / 1000;
          if (elapsed > 0 && sample.bytes >= before.bytes) {
            bitrate += ((sample.bytes - before.bytes) * 8) / elapsed;
            measuredBytes = true;
          }
          const dl = sample.lost - before.lost,
            dr = sample.received - before.received;
          if (
            Number.isFinite(dl) &&
            Number.isFinite(dr) &&
            dl >= 0 &&
            dr >= 0 &&
            dl + dr > 0
          ) {
            lost += dl;
            received += dr;
            measuredLoss = true;
          }
        }
        previous = current;
        if (!measuredBytes) bitrate = null;
        const loss = measuredLoss ? lost / (lost + received) : null;
        const known = Number.isFinite(rtt) || loss !== null;
        const poor =
          (rtt != null && rtt > 0.4) ||
          (loss != null && loss > 0.05) ||
          outgoing.some((out) => out.qualityLimitationReason === "bandwidth");
        const healthy =
          known &&
          (rtt == null || rtt < 0.2) &&
          (loss == null || loss < 0.02) &&
          !poor;
        bad = poor ? bad + 1 : 0;
        good = healthy ? good + 1 : 0;
        if (
          Date.now() - lastChange > 10000 &&
          ((bad >= 2 && level > 0) || (good >= 8 && level < 2))
        ) {
          const old = level;
          level += bad >= 2 ? -1 : 1;
          try {
            await apply();
            lastChange = Date.now();
            bad = good = 0;
          } catch (_) {
            level = old;
          }
        }
        report(
          JSON.stringify({
            profile: ["Tiết kiệm", "Tiêu chuẩn", "HD"][level],
            bitrate,
            rttMs: rtt == null ? null : rtt * 1000,
            lossPct: loss == null ? null : loss * 100,
            fps:
              Math.max(...outgoing.map((out) => out.framesPerSecond ?? 0)) ||
              null,
          }),
        );
      } catch (_) {
        /* Missing samples never count as a healthy network. */
      } finally {
        busy = false;
      }
    }, 2000);
    return () => {
      stopped = true;
      clearInterval(timer);
    };
  };
  window.mmrPeers = (send, ice) => {
    const files = new Map(),
      peers = new Map();
    let closed = false;
    function end(id) {
      const item = peers.get(id);
      if (!item) return;
      peers.delete(id);
      clearTimeout(item.timer);
      item.fail?.(Error("Đã ngắt kết nối trực tiếp."));
      item.pc.close();
    }
    const windowSize = 16;
    function begin(id, participant, servers, relay) {
      if (closed || peers.size >= 4 || peers.has(id)) throw Error("P2P_BUSY");
      const iceServers = [];
      for (const server of servers) {
        const urls = [server.urls].flat().filter((url) =>
          (relay ? /^turns?:/i : /^stuns?:/i).test(url));
        if (!urls.length) continue;
        if (!relay) iceServers.push({ urls });
        else if (server.username && server.credential)
          iceServers.push({ urls, username: server.username, credential: server.credential });
      }
      if (relay && !iceServers.length) throw Error("TURN_UNAVAILABLE");
      const pc = new RTCPeerConnection({ iceServers, iceTransportPolicy: relay ? "relay" : "all" });
      const item = { pc, participant };
      item.touch = () => {
        clearTimeout(item.timer);
        item.timer = setTimeout(() => end(id), 30000);
      };
      item.touch();
      peers.set(id, item);
      pc.onconnectionstatechange = () => {
        if (["failed", "closed"].includes(pc.connectionState)) end(id);
      };
      return item;
    }
    return {
      add(id, file) {
        if (!files.has(id) && files.size >= 16) throw Error("P2P_FILE_LIMIT");
        files.set(id, file);
      },
      remove(id) {
        files.delete(id);
      },
      retain(members) {
        for (const [id, p] of peers)
          if (p.participant && !members.includes(p.participant)) end(id);
      },
      async event(type, body) {
        const { transferId: id, fileId, participantId, sdp, shareId } = body;
        const relay = body.relay === true;
        if (type === "P2P_RTC_ANSWER") {
          const p = peers.get(id);
          if (p && p.requested === fileId) {
            p.participant = participantId;
            p.window = body.window === windowSize ? windowSize : 1;
            try {
              await p.pc.setRemoteDescription({ type: "answer", sdp });
            } catch (error) {
              end(id);
              throw error;
            }
          }
          return;
        }
        const file = files.get(shareId);
        if (!file) return;
        const item = begin(id, participantId, await ice().catch(() => []), relay),
          pc = item.pc;
        try {
          pc.ondatachannel = ({ channel }) => {
            if (channel.label !== "mmr-file-v1" || item.channel) {
              end(id);
              return;
            }
            item.channel = channel;
            let next = null, queued = 0, writing = Promise.resolve();
            channel.onclose = channel.onerror = () => end(id);
            channel.onmessage = async ({ data }) => {
              try {
                if (
                  queued >= windowSize ||
                  files.get(shareId) !== file ||
                  typeof data !== "string" ||
                  !/^\d{1,16}$/.test(data)
                )
                  throw Error("INVALID_OFFSET");
                const at = Number(data);
                if (
                  !Number.isSafeInteger(at) ||
                  at >= file.size ||
                  (next != null && at !== next)
                )
                  throw Error("INVALID_OFFSET");
                item.touch();
                const until = next = Math.min(at + chunkSize, file.size);
                queued++;
                writing = writing.then(async () => {
                  const bytes = await file.slice(at, until).arrayBuffer();
                  if (peers.get(id) !== item || files.get(shareId) !== file) return;
                  channel.send(bytes);
                  queued--;
                }).catch(() => end(id));
              } catch (_) {
                end(id);
              }
            };
          };
          await pc.setRemoteDescription({ type: "offer", sdp });
          await send("P2P_RTC_ANSWER", {
            transferId: id,
            fileId,
            sdp: await description(pc, false, true),
            ...(relay ? { relay: true } : {}),
            ...(body.window === windowSize ? { window: windowSize } : {}),
          });
        } catch (error) {
          end(id);
          throw error;
        }
      },
      async receive(fileId, size, offset, write) {
        if (offset === size) return;
        const servers = await ice().catch(() => []);
        for (const relay of [false, true]) {
          const id = crypto.randomUUID();
          try {
            const item = begin(id, null, servers, relay);
            item.requested = fileId;
            item.window = 1;
            const channel = item.pc.createDataChannel("mmr-file-v1", { ordered: true });
            channel.binaryType = "arraybuffer";
            const ready = new Promise((resolve, reject) => {
              channel.onopen = resolve;
              item.fail = reject;
            });
            ready.catch(() => {});
            channel.onclose = channel.onerror = () => end(id);
            await deadline((async () => {
              const sdp = await description(item.pc, true, true);
              if (peers.get(id) !== item) throw Error("P2P_UNAVAILABLE");
              await send("P2P_RTC_OFFER", {
                transferId: id, fileId, sdp, window: windowSize,
                ...(relay ? { relay: true } : {}),
              });
              await ready;
            })(), 8000);
            const queue = [];
            let requested = offset, wake;
            channel.onmessage = ({ data }) => {
              if (queue.length >= item.window) return end(id);
              queue.push(data);
              wake?.();
            };
            while (offset < size) {
              if (peers.get(id) !== item) throw Error("P2P_UNAVAILABLE");
              item.touch();
              while (requested < size && requested - offset < item.window * chunkSize) {
                channel.send(String(requested));
                requested += chunkSize;
              }
              if (!queue.length) {
                await deadline(new Promise((resolve, reject) => {
                  wake = resolve;
                  item.fail = reject;
                }));
                wake = null;
              }
              const data = queue.shift();
              if (!(data instanceof ArrayBuffer) ||
                  data.byteLength !== Math.min(chunkSize, size - offset)) throw Error("INVALID_CHUNK");
              try { await write(new Uint8Array(data)); }
              catch (_) { throw Error("DISK_WRITE"); }
              offset += data.byteLength;
            }
            return;
          } catch (error) {
            if (closed || ["P2P_BUSY", "DISK_WRITE", "INVALID_CHUNK"].includes(error.message)) throw error;
          } finally {
            end(id);
          }
        }
        throw Error("P2P_UNAVAILABLE");
      },
      close() {
        closed = true;
        files.clear();
        for (const id of peers.keys()) end(id);
      },
    };
  };
})();

(() => {
  let context;
  function unlock() {
    if (!window.AudioContext) return;
    context ??= new AudioContext();
    if (context.state === 'suspended') context.resume().catch(() => {});
  }
  window.addEventListener('pointerdown', unlock, { once: true });
  window.addEventListener('keydown', unlock, { once: true });
  window.mmrInboxSound = () => {
    if (context?.state !== 'running') return;
    const tone = context.createOscillator(), gain = context.createGain();
    const start = context.currentTime;
    tone.frequency.setValueAtTime(660, start);
    tone.frequency.setValueAtTime(880, start + 0.09);
    gain.gain.setValueAtTime(0.06, start);
    gain.gain.exponentialRampToValueAtTime(0.0001, start + 0.38);
    tone.connect(gain).connect(context.destination);
    tone.start(start);
    tone.stop(start + 0.4);
  };
})();
