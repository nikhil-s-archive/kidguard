// ---- Video call core, shared by the parent page (call.js) and the child phone's call screen (ui/call.html) ----
// Low bandwidth on purpose (docs/flows/call.md): 320x240 at 15 fps capped at 150 kbps, Opus mono 24 kbps with DTX
// (silence sends almost nothing) and FEC; picture turns off by itself on a weak link (sound stays). Non-trickle ICE:
// one SDP each way through the relay, nothing else. Media goes straight between the two devices (TURN only when needed).
const RTC = (() => {
  const VIDEO_BPS = 420e3, AUDIO_BPS = 28e3, LOW_BPS = 90e3;
  // live camera & video call presets (auto adapts higher on fast direct P2P links)
  const PROFILES = {
    cam: {
      hd: { w: 1280, h: 720, fps: 24, bps: 750e3, abps: 32e3 },
      auto: { w: 960, h: 540, fps: 20, bps: 600e3, abps: 32e3 },
      sd: { w: 480, h: 360, fps: 12, bps: 220e3, abps: 24e3 },
    },
    call: {
      hd: { w: 640, h: 480, fps: 24, bps: 500e3, abps: 32e3 },
      auto: { w: 640, h: 480, fps: 20, bps: 420e3, abps: 28e3 },
      sd: { w: 320, h: 240, fps: 15, bps: 160e3, abps: 24e3 },
    },
  };
  const prof = (isCam, q) => PROFILES[isCam ? "cam" : "call"][q === "hd" || q === "sd" ? q : "auto"];
  const want = (video, q = "auto") => {
    const p = prof(false, q);
    return {
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 },
      video: video ? { facingMode: "user", width: { ideal: p.w }, height: { ideal: p.h }, frameRate: { ideal: p.fps, max: p.fps } } : false,
    };
  };
  // our SDP asks the other side's encoder for: Opus mono, FEC/DTX; video capped at vbps (b=AS, kbps)
  function tune(sdp, vbps = VIDEO_BPS, abps = AUDIO_BPS) {
    const pt = (sdp.match(/a=rtpmap:(\d+) opus\/48000/i) || [])[1];
    if (pt) sdp = sdp.replace(new RegExp(`a=fmtp:${pt} ([^\\r\\n]*)`), (m, p) => {
      const o = {};
      for (const kv of p.split(";")) { const [k, v] = kv.trim().split("="); if (k) o[k] = v; }
      Object.assign(o, { stereo: "0", "sprop-stereo": "0", useinbandfec: "1", usedtx: "1", maxaveragebitrate: String(abps), maxplaybackrate: "16000" });
      return `a=fmtp:${pt} ` + Object.entries(o).map(([k, v]) => k + "=" + v).join(";");
    });
    const L = sdp.split("\r\n"), out = [];
    let vid = false, capped = false;
    for (const l of L) {
      if (l.startsWith("m=")) { vid = l.startsWith("m=video"); capped = false; }
      if (vid && l.startsWith("b=")) continue;   // ours replaces any
      out.push(l);
      if (vid && !capped && l.startsWith("c=")) { out.push("b=AS:" + Math.round(vbps / 1000)); capped = true; }
    }
    return out.join("\r\n");
  }
  // the senders' own caps (Chrome honours these even when the other side ignores b=AS)
  async function cap(pc, vbps = VIDEO_BPS, fps = 20, abps = AUDIO_BPS) {
    for (const s of pc.getSenders()) {
      if (!s.track) continue;
      try {
        const p = s.getParameters();
        if (!p.encodings || !p.encodings.length) p.encodings = [{}];
        p.encodings[0].maxBitrate = s.track.kind === "video" ? vbps : abps;
        if (s.track.kind === "video") { p.encodings[0].maxFramerate = fps; p.degradationPreference = "balanced"; }
        await s.setParameters(p);
      } catch {}
    }
  }
  const gathered = (pc, ms) => new Promise(res => {
    if (pc.iceGatheringState === "complete") return res();
    const t = setTimeout(res, ms);
    pc.addEventListener("icegatheringstatechange", () => { if (pc.iceGatheringState === "complete") { clearTimeout(t); res(); } });
  });
  // "listen around": the surroundings are the point, so no echo cancel / noise suppression (they eat quiet far sounds); gain stays
  const wantEar = () => ({ audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: true, channelCount: 1 }, video: false });
  // live camera, phone side: one camera (front / back), the surroundings' sound only when the parent asked for it
  const wantCam = (c) => {
    const p = prof(true, c.q);
    return {
      video: { facingMode: c.back ? "environment" : "user", width: { ideal: p.w }, height: { ideal: p.h }, frameRate: { ideal: p.fps, max: 30 } },
      audio: c.snd ? wantEar().audio : false,
    };
  };
  async function media(video, q) {
    try { return await navigator.mediaDevices.getUserMedia(want(video, q)); }
    catch (e) { if (!video) throw e; return navigator.mediaDevices.getUserMedia(want(false, q)); }   // no camera / camera refused: sound only
  }

  /**
   * o.listen = "listen around": the caller (parent) only receives, the answering phone (offer given) sends its mic only; no camera,
   * no mic prompt on the parent. Parent: remote = an <audio>.
   * o.cam = {back, snd} "live camera": the same one-way shape with the phone's camera (+ its mic when snd); parent remote = a <video>.
   * o: { ice, offer?: the caller's SDP (we answer), video: bool, listen?: bool, local: <video>, remote: <video>, onState(s), onMsg(m), onNet(n) }
   * -> call { sdp (send it), accept(answerSdp), send(msg), mute(on), camera(on), stats(), close() }.
   * onState: "connecting" | "connected" | "disconnected" | "failed" | "closed". onNet: { low, relay, kbps, mb }.
   */
  async function open(o) {
    const L = !!o.listen, C = o.cam || null, ONE = L || !!C, q = o.q || (C && C.q) || "auto", pr = prof(!!C, q), vbps = pr.bps;
    let curAud = o.aud || (C && C.aud) || (C && C.snd ? "mic" : L ? "mic" : "");
    const adpcmInit = ONE && (curAud === "app" || curAud === "both");
    const stream = ONE ? (o.offer ? (L && adpcmInit ? null : await navigator.mediaDevices.getUserMedia(C ? wantCam({ ...C, snd: C.snd && !adpcmInit }) : wantEar())) : null) : await media(o.video !== false, q);
    const pc = new RTCPeerConnection({ iceServers: o.ice || [], bundlePolicy: "max-bundle", rtcpMuxPolicy: "require" });
    if (ONE) {   // the phone adds its tracks after it has our offer
      if (!o.offer) { if (C) pc.addTransceiver("video", { direction: "recvonly" }); if (!adpcmInit && (!C || C.snd)) pc.addTransceiver("audio", { direction: "recvonly" }); }
    } else for (const t of stream.getTracks()) pc.addTrack(t, stream);
    if (o.local && stream) { o.local.muted = true; o.local.srcObject = stream; }
    let rs = null;   // one way: picture + sound in one stream (a replaceTrack sender may send no msid)
    pc.ontrack = (e) => {
      let ms = e.streams[0] || null;
      if (ONE) { rs = rs || new MediaStream(); if (!rs.getTracks().includes(e.track)) rs.addTrack(e.track); ms = rs; }
      if (o.remote && ms && o.remote.srcObject !== ms) { o.remote.srcObject = ms; if (ONE) { try { o.remote.play().catch(() => {}); } catch {} } }
    };
    let dc = null, closed = false, lowN = 0, autoOff = false, camOn = !!stream && stream.getVideoTracks().length > 0, net = { low: false, relay: false, kbps: 0, mb: 0 };
    let audOn = false, lastAErr = "";
    const hasRtcAud = () => !!(stream && stream.getAudioTracks().length);
    const wantAud = () => ONE && !!o.offer && (curAud === "app" || curAud === "both" || (curAud === "mic" && !hasRtcAud()));
    const sleepMs = ms => new Promise(r => setTimeout(r, ms));
    async function pumpAud(ch) {
      if (audOn) return;
      audOn = true;
      try {
        while (!closed && ch.readyState === "open" && wantAud()) {
          let r;
          try { r = await fetch("/audio", { cache: "no-store" }); } catch { break; }
          if (!r.ok) break;
          const aErr = r.headers.get("X-KG-AErr") || "";
          if (aErr !== lastAErr) { lastAErr = aErr; try { ch.send(JSON.stringify({ t: "audSt", mode: curAud || "off", ok: !aErr, err: aErr })); } catch {} }
          const buf = await r.arrayBuffer();
          if (closed || ch.readyState !== "open" || !wantAud()) break;
          if (buf.byteLength > 2) {
            if (ch.bufferedAmount <= 196608) { try { ch.send(buf); } catch { break; } }
            await sleepMs(2);
          } else {
            await sleepMs(15);
          }
        }
      } finally { audOn = false; }
    }
    const wire = (ch) => {
      dc = ch; ch.binaryType = "arraybuffer";
      ch.onopen = () => {
        if (ONE && o.offer && wantAud()) {
          if (typeof KG === "object" && KG.setAudio) try { ch.send(JSON.stringify({ t: "caps", aud: ["app", "mic", "both"] })); } catch {}
          pumpAud(ch);
        }
      };
      ch.onmessage = (e) => {
        if (typeof e.data !== "string") { o.onBin && o.onBin(e.data); return; }
        let m; try { m = JSON.parse(e.data); } catch { return; }
        if (m.t === "aud" && ONE && o.offer && !hasRtcAud() && typeof KG === "object" && KG.setAudio) {
          const v = m.v === "app" || m.v === "mic" || m.v === "both" ? m.v : "off";
          const res = JSON.parse(KG.setAudio(v) || "{}");
          curAud = res.mode === "app" || res.mode === "mic" || res.mode === "both" ? res.mode : "";
          lastAErr = res.err || "";
          try { ch.send(JSON.stringify({ t: "audSt", mode: curAud || "off", ok: !lastAErr, err: lastAErr })); } catch {}
          if (wantAud()) pumpAud(ch);
          return;
        }
        o.onMsg && o.onMsg(m);
      };
    };
    if (o.offer) pc.ondatachannel = (e) => wire(e.channel); else wire(pc.createDataChannel("kg"));
    pc.onconnectionstatechange = () => o.onState && o.onState(pc.connectionState);
    if (o.offer) await pc.setRemoteDescription({ type: "offer", sdp: o.offer });
    if (ONE && o.offer) {
      // each m-line the parent offered gets our track of that kind; we receive nothing from the parent
      let sent = 0;
      for (const tr of pc.getTransceivers()) {
        const k = tr.receiver && tr.receiver.track && tr.receiver.track.kind, tk = k && stream && stream.getTracks().find(x => x.kind === k);
        if (!tk) { tr.direction = "inactive"; continue; }
        await tr.sender.replaceTrack(tk);
        try { tr.sender.setStreams(stream); } catch {}
        tr.direction = "sendonly"; sent++;
      }
      if (!sent && !(L && adpcmInit)) throw new Error(C ? "no video" : "no audio");
    }
    const d = o.offer ? await pc.createAnswer() : await pc.createOffer();
    await pc.setLocalDescription({ type: d.type, sdp: tune(d.sdp, vbps, pr.abps) });
    await cap(pc, vbps, pr.fps, pr.abps);
    await gathered(pc, 5000);   // TURN can be slow to answer; send what we have by then

    const vSender = () => pc.getSenders().find(s => s.track && s.track.kind === "video");
    const send = (m) => { try { if (dc && dc.readyState === "open") dc.send(JSON.stringify(m)); } catch {} };
    const setCam = (on) => { const s = vSender(); if (s) s.track.enabled = on; send({ t: "cam", on }); };
    // every 2 s: link quality; under LOW_BPS three times in a row = picture off (sound keeps going), back on when it recovers
    const timer = setInterval(async () => {
      if (closed || pc.connectionState !== "connected") return;
      let pair = null, bytes = 0;
      try {
        const rep = await pc.getStats();
        rep.forEach(r => { if (r.type === "transport" && r.selectedCandidatePairId) pair = rep.get(r.selectedCandidatePairId); });
        if (!pair) rep.forEach(r => { if (r.type === "candidate-pair" && r.nominated && r.state === "succeeded") pair = r; });
        if (pair) {
          const lc = rep.get(pair.localCandidateId), rc = rep.get(pair.remoteCandidateId);
          net.relay = !!((lc && lc.candidateType === "relay") || (rc && rc.candidateType === "relay"));
          net.kbps = Math.round((pair.availableOutgoingBitrate || 0) / 1000);
          bytes = (pair.bytesSent || 0) + (pair.bytesReceived || 0);
          net.mb = Math.round(bytes / 1e5) / 10;
        }
      } catch { return; }
      if (pair && pair.availableOutgoingBitrate) {
        lowN = pair.availableOutgoingBitrate < LOW_BPS ? lowN + 1 : 0;
        // live camera (C): the picture is the point, the encoder lowers its size instead of turning it off
        if (lowN >= 3 && camOn && !autoOff && !C) { autoOff = true; setCam(false); }
        else if (autoOff && pair.availableOutgoingBitrate > LOW_BPS * 2) { autoOff = false; if (camOn) setCam(true); }
        // Auto profile: boost bitrate on crisp direct P2P links, throttle gently when relayed/congested
        if (q === "auto" && (!C || stream) && !autoOff) {
          const fast = !net.relay && pair.availableOutgoingBitrate > 650e3;
          const targetBps = fast ? prof(!!C, "hd").bps : net.relay ? prof(!!C, "sd").bps : pr.bps;
          const targetFps = fast ? prof(!!C, "hd").fps : net.relay ? prof(!!C, "sd").fps : pr.fps;
          await cap(pc, targetBps, targetFps, pr.abps);
        }
      }
      net.low = autoOff;
      o.onNet && o.onNet({ ...net });
    }, 2000);

    return {
      sdp: pc.localDescription.sdp,
      hasVideo: camOn,
      accept: (sdp) => pc.setRemoteDescription({ type: "answer", sdp }),
      send,
      mute: (on) => { if (!stream) return; for (const t of stream.getAudioTracks()) t.enabled = !on; send({ t: "mic", on: !on }); },
      camera: (on) => { camOn = on; if (!autoOff) setCam(on); },
      // live camera, phone side: the other camera on the same sender (no new offer). The old one is closed first (many phones
      // can't open two at once); when the other one fails the old one is opened again. -> true when the switch worked.
      flip: async (back) => {
        const s = pc.getSenders().find(x => x.track && x.track.kind === "video"); if (!s || !C || !stream) return false;
        const old = stream.getVideoTracks()[0];
        if (old) { old.stop(); stream.removeTrack(old); }
        const open1 = async (b) => (await navigator.mediaDevices.getUserMedia({ video: wantCam({ back: b, q: C.q }).video })).getVideoTracks()[0];
        let tr = null, ok = true;
        try { tr = await open1(back); } catch { ok = false; try { tr = await open1(C.back); } catch {} }
        if (!tr) return false;
        stream.addTrack(tr); await s.replaceTrack(tr); const curP = prof(true, C.q); await cap(pc, curP.bps, curP.fps, curP.abps);
        if (ok) C.back = back;
        return ok;
      },
      setQuality: async (nq) => {
        const np = prof(!!C, nq);
        if (C) C.q = nq;
        const s = vSender();
        if (s && s.track) { try { await s.track.applyConstraints({ width: { ideal: np.w }, height: { ideal: np.h }, frameRate: { ideal: np.fps, max: 30 } }); } catch {} }
        await cap(pc, np.bps, np.fps, np.abps);
      },
      net: () => ({ ...net }),
      close: () => {
        if (closed) return; closed = true; clearInterval(timer);
        try { send({ t: "bye" }); } catch {}
        if (stream) for (const t of stream.getTracks()) t.stop();
        setTimeout(() => { try { pc.close(); } catch {} }, 200);   // let "bye" leave first
      },
    };
  }
  const can = () => !!(window.isSecureContext && window.RTCPeerConnection && navigator.mediaDevices && navigator.mediaDevices.getUserMedia);
  const canListen = () => !!window.RTCPeerConnection;   // the parent only receives: no camera / mic needed
  return { open, can, canListen, tune };
})();
