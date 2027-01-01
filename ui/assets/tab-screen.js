// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// --- live screen + remote control -------------------------------------------
// Runs independently of the 4 s state poll (refresh() never redraws the screen tab).
// on: the kid the parent pressed "Start viewing" for (owner 2026-11-20: opening the tab must not start it; leaving the tab ends it)
// k: the kid frames are being asked from now (screenStop tells that phone to stop at once)
const scr = { rec: null, gen: 0, url: null, seq: 0, frames: [], lat: 0, liveT: null, view: true, fs: false, hud: true, err: "", msg: "", off: false, blob: null, idle: false, on: null, k: null, pc: null, dc: null, p2p: null, noP2p: "", q: (() => { try { return localStorage.getItem("kg_scr_q") || "auto"; } catch { return "auto"; } })(), boost: false, boostSt: "off", aud: "off", audErr: "", dec: null, decCodec: "", decTs: 0, hWaitKey: true, h264Has: false, hErrs: 0, hErrAt: 0, kfAt: 0, noH264: false, aCtx: null, aGain: null, aDest: null, aNext: 0, aSt: null, aAc: null, mAc: null, noMjpeg: "" };   // off: the last frame answer was "screen off"
// Nobody touched the page for 5 min: stop asking for frames (the kid's phone keeps capturing and uploading as long as we ask,
// and its "a parent is watching" notice stays up). One button brings the picture back.
const SCR_IDLE = 300000;
function screenIdle() { const b = scr.blob; screenStop(); scr.idle = true; scr.blob = b; screenMsg(""); screenCtl(); }   // the last picture can still be saved
// screen errors from the phone (Acc.lastError): keys "se.<code>"
const sleep = ms => new Promise(r => setTimeout(r, ms));
const errText = e => tc("se.", e, e ? t("se.unknown", e) : "");

function screenMsg(t) { scr.msg = t; const m = $("#s-msg"); if (m) m.textContent = t; }
function screenStat() {
  const el = $("#s-stat"); if (!el) return;
  const now = performance.now(); scr.frames = scr.frames.filter(t => now - t < 5000);
  const fps = scr.frames.length > 1 ? (scr.frames.length - 1) / ((scr.frames[scr.frames.length - 1] - scr.frames[0]) / 1000) : 0;
  const recTxt = scr.rec ? " · " + t("rec.on", vrec.mm(Date.now() - scr.rec.t0)) : "";
  el.textContent = (scr.frames.length ? t("scr.watching") + " · " + (st => scr.lat < 0 ? st.split(" · ")[0] : st)(t("scr.stat", fps.toLocaleString(lang, { maximumFractionDigits: 1, minimumFractionDigits: 1 }), Math.round(scr.lat))) : "") + recTxt;
  const fsEl = $("#s-stat-fs"); if (fsEl) fsEl.textContent = el.textContent || t("connecting");
}
function scrEl() { const cv = $("#s-cv"); return cv && !cv.hidden && cv.width ? cv : $("#s-img"); }
function scrHasPic() { const cv = $("#s-cv"); return !!(scr.blob || (scr.h264Has && cv && cv.width)); }
scr.canH264 = () => !scr.noH264 && typeof VideoDecoder === "function" && typeof EncodedVideoChunk === "function";
scr.wantCodec = () => scr.canH264() ? "h264" : "jpeg";
scr.liveMsg = (kf = false) => ({ t: "live", ...(scr.aud === "mic" ? { aud: "mic" } : {}), ...(scr.boost ? { smooth: true } : {}), q: scr.q, codec: scr.wantCodec(), ...(kf ? { kf: 1 } : {}) });
scr.parseAvc = d => {
  for (let i = 0; i + 7 < d.length; i++) {
    let off = 0;
    if (d[i] === 0 && d[i + 1] === 0 && d[i + 2] === 1) off = i + 3;
    else if (d[i] === 0 && d[i + 1] === 0 && d[i + 2] === 0 && d[i + 3] === 1) off = i + 4;
    if (off && (d[off] & 0x1f) === 7 && off + 3 < d.length) {
      const h = n => n.toString(16).padStart(2, "0").toUpperCase();
      return `avc1.${h(d[off + 1])}${h(d[off + 2])}${h(d[off + 3])}`;
    }
  }
  return "avc1.42E01F";
};
scr.h264Stop = () => {
  if (scr.dec) { try { scr.dec.close(); } catch {} scr.dec = null; }
  scr.decCodec = ""; scr.decTs = 0; scr.hWaitKey = true; scr.h264Has = false;
  const cv = $("#s-cv"), img = $("#s-img");
  if (cv) cv.hidden = true;
  if (img) img.hidden = false;
};
scr.h264ReqKf = () => {
  const now = Date.now();
  if (now - scr.kfAt < 700) return;
  scr.kfAt = now;
  if (scr.dc && scr.dc.readyState === "open") { try { scr.dc.send('{"t":"kf"}'); } catch {} }
  else if (scr.ws && scr.ws.readyState === 1) { try { scr.ws.send(JSON.stringify(scr.liveMsg(true))); } catch {} }
};
scr.h264Fail = () => {
  if (scr.dec) { try { scr.dec.close(); } catch {} scr.dec = null; }
  scr.decCodec = ""; scr.hWaitKey = true;
  const now = Date.now();
  scr.hErrs = now - scr.hErrAt < 4000 ? scr.hErrs + 1 : 1; scr.hErrAt = now;
  if (scr.hErrs >= 3) {
    scr.noH264 = true;
    if (scr.dc && scr.dc.readyState === "open") { try { scr.dc.send('{"t":"codec","v":"jpeg"}'); } catch {} }
    else if (scr.ws && scr.ws.readyState === 1) { try { scr.ws.send(JSON.stringify(scr.liveMsg())); } catch {} }
    return;
  }
  scr.h264ReqKf();
};
scr.h264Play = (key, nal) => {
  if (!scr.canH264()) { scr.h264Fail(); return; }
  if (scr.hWaitKey && !key) { scr.h264ReqKf(); return; }
  if (key) {
    scr.hWaitKey = false;
    const codec = scr.parseAvc(nal);
    if (!scr.dec || scr.decCodec !== codec || scr.dec.state === "closed") {
      if (scr.dec) { try { scr.dec.close(); } catch {} scr.dec = null; }
      try {
        const dec = new VideoDecoder({
          output: frame => {
            try {
              const cv = $("#s-cv"), img = $("#s-img"), box = $("#s-box");
              if (!cv || scr.on !== cur || scr.idle || scr.dec !== dec) return;
              const w = frame.displayWidth || frame.codedWidth, h = frame.displayHeight || frame.codedHeight;
              if (w && h) {
                if (cv.width !== w || cv.height !== h) { cv.width = w; cv.height = h; }
                const cx = cv.getContext("2d");
                if (cx) cx.drawImage(frame, 0, 0, w, h);
                if (cv.hidden) cv.hidden = false;
                if (img && !img.hidden) { img.hidden = true; img.removeAttribute("src"); }
                if (box) box.classList.toggle("land", w > h);
                const first = !scr.h264Has;
                scr.h264Has = true; scr.blob = null;
                scr.recDraw();
                scr.lat = -1; scr.frames.push(performance.now()); screenMsg(""); screenStat();
                if (scr.off || first) { scr.off = false; screenCtl(); }
              }
            } finally { try { frame.close(); } catch {} }
          },
          error: () => { if (scr.on === cur) scr.h264Fail(); }
        });
        try { dec.configure({ codec, optimizeForLatency: true, hardwareAcceleration: "prefer-hardware" }); }
        catch { dec.configure({ codec, optimizeForLatency: true, hardwareAcceleration: "no-preference" }); }
        scr.dec = dec; scr.decCodec = codec;
      } catch { scr.h264Fail(); return; }
    }
  }
  if (!scr.dec || scr.dec.state !== "configured") return;
  if (!key && scr.dec.decodeQueueSize > 8) { scr.hWaitKey = true; scr.h264ReqKf(); return; }
  try {
    scr.decTs = (scr.decTs || 0) + 33333;
    scr.dec.decode(new EncodedVideoChunk({ type: key ? "key" : "delta", timestamp: scr.decTs, data: nal }));
  } catch { scr.h264Fail(); }
};
function showFrame(blob, lat) {
  if (scr.dec || scr.h264Has) scr.h264Stop();
  const old = scr.url; scr.url = URL.createObjectURL(blob);
  const img = $("#s-img"), cv = $("#s-cv"), box = $("#s-box");
  if (cv && !cv.hidden) cv.hidden = true;
  if (img) {
    if (img.hidden) img.hidden = false;
    img.onload = () => {
      if (box && img.naturalWidth && img.naturalHeight) box.classList.toggle("land", img.naturalWidth > img.naturalHeight);
      scr.recDraw();
    };
    img.src = scr.url;
  }
  if (old) URL.revokeObjectURL(old);
  const first = !scr.blob;
  scr.blob = blob;
  scr.lat = lat; scr.frames.push(performance.now()); screenMsg(""); screenStat();
  if (scr.off || first) { scr.off = false; screenCtl(); }
}
// Record (vrec, call.js): each frame is drawn on a canvas, the canvas stream is recorded; stops with the viewing (file saved then)
scr.recDraw = () => {   // draws active <img> or <canvas> onto the recording canvas (fast + even on static screen)
  const r = scr.rec, el = scrEl(), cv = $("#s-cv"); if (!r || !el) return;
  if (el === cv ? !cv.width : (!el.complete || !el.naturalWidth)) return;
  try {
    r.cx.drawImage(el, 0, 0, r.cv.width, r.cv.height);
    if (r.vt && r.vt.requestFrame) r.vt.requestFrame();
  } catch {}
}
scr.recBtn = () => {
  const b = $("#s-rec"), fb = $("#s-rec-fs");
  const dis = !scr.rec && !(scrHasPic() && scr.on === cur && !scr.idle);
  const recMm = scr.rec ? vrec.mm(Date.now() - scr.rec.t0) : "";
  const h = `${ic(scr.rec ? "square" : "circle")} ${scr.rec ? t("rec.on", recMm) : t("rec.start")}`;
  if (b) { b.hidden = !vrec.can(true); b.disabled = dis; b.setAttribute("aria-pressed", String(!!scr.rec)); if (b.innerHTML !== h) b.innerHTML = h; }
  if (fb) {
    fb.hidden = !vrec.can(true); fb.disabled = dis; fb.setAttribute("aria-pressed", String(!!scr.rec));
    fb.classList.toggle("bad", !!scr.rec); fb.classList.toggle("ic-only", !scr.rec);
    const fh = scr.rec ? `${ic("square")} <span>${recMm}</span>` : ic("circle");
    if (fb.innerHTML !== fh) fb.innerHTML = fh;
    fb.setAttribute("aria-label", scr.rec ? t("rec.on", recMm) : t("rec.start"));
  }
  screenStat();
}
scr.recToggle = async () => {
  if (scr.rec) return scr.rec.stop();
  if (!scrHasPic() || scr.on !== cur || !vrec.can(true)) return;
  const el = scrEl(), cv0 = $("#s-cv"); if (!el) return;
  if (el !== cv0) try { await el.decode(); } catch {}
  const mw = el === cv0 ? cv0.width : el.naturalWidth, mh = el === cv0 ? cv0.height : el.naturalHeight;
  if (!mw || !mh || scr.rec) return;
  if (scr.aud !== "off") scr.audUnlock();
  const cv = document.createElement("canvas");
  cv.width = Math.max(2, (mw + 1) & ~1);
  cv.height = Math.max(2, (mh + 1) & ~1);
  const cx = cv.getContext("2d"); cx.drawImage(el, 0, 0, cv.width, cv.height);
  const vs = cv.captureStream(20), vt = vs.getVideoTracks()[0] || null;
  const audTracks = scr.aud !== "off" && scr.aDest ? scr.aDest.stream.getAudioTracks().filter(t => t.readyState === "live")
    : scr.aud === "mic" && scr.aSt ? scr.aSt.getAudioTracks().filter(t => t.readyState === "live") : [];
  const stream = audTracks.length ? new MediaStream([...vs.getVideoTracks(), ...audTracks]) : vs;
  const o = { cv, cx, vt, tick: 0, draw: 0 };
  const r = vrec.start(stream, vrec.name(cur, "screen"), () => {
    if (scr.rec === o) scr.rec = null;
    clearInterval(o.tick); clearInterval(o.draw);
    scr.recBtn();
  });
  if (!r) return;
  Object.assign(o, r, {
    tick: setInterval(scr.recBtn, 1000),
    draw: setInterval(() => { if (scr.rec === o) scr.recDraw(); }, 200),
  });
  scr.rec = o; actAt = Date.now(); scr.recDraw(); scr.recBtn();
}
scr.blobOf = d => new Blob([d], { type: d[0] === 0x52 && d[1] === 0x49 ? "image/webp" : "image/jpeg" });
scr.tuneSdp = sdp => {
  const pt = (sdp.match(/a=rtpmap:(\d+) opus\/48000/i) || [])[1];
  if (!pt) return sdp;
  return sdp.replace(new RegExp(`a=fmtp:${pt} ([^\\r\\n]*)`), (m, p) => {
    const o = {};
    for (const kv of p.split(";")) { const [k, v] = kv.trim().split("="); if (k) o[k] = v; }
    Object.assign(o, { stereo: "0", "sprop-stereo": "0", useinbandfec: "1", usedtx: "1", maxaveragebitrate: "32000" });
    return `a=fmtp:${pt} ` + Object.entries(o).map(([k, v]) => k + "=" + v).join(";");
  });
};
scr.adpcm = audAdpcm;
scr.audUnlock = () => {
  const AC = window.AudioContext || window.webkitAudioContext;
  if (!AC) return;
  if (!scr.aCtx) {
    try {
      const ctx = new AC();
      const gain = ctx.createGain();
      gain.gain.value = 1;
      gain.connect(ctx.destination);
      let dest = null;
      try {
        dest = ctx.createMediaStreamDestination(); gain.connect(dest);
        // keep a silent audio clock flowing into dest so MediaRecorder never stalls on silence
        const sGain = ctx.createGain(); sGain.gain.value = 0; sGain.connect(dest);
        const sSrc = ctx.createConstantSource ? ctx.createConstantSource() : ctx.createOscillator();
        sSrc.connect(sGain); sSrc.start();
      } catch {}
      scr.aCtx = ctx; scr.aGain = gain; scr.aDest = dest; scr.aNext = 0;
    } catch { return; }
  }
  if (scr.aCtx && scr.aCtx.state === "suspended") try { scr.aCtx.resume().catch(() => {}); } catch {}
};
scr.audPlay = (rate, d) => {
  if (scr.aud === "off") return;
  scr.audUnlock();
  const ctx = scr.aCtx, pcm = scr.adpcm(d);
  if (!ctx || !pcm || !pcm.length) return;
  try {
    const ab = ctx.createBuffer(1, pcm.length, rate || 24000);
    if (ab.copyToChannel) ab.copyToChannel(pcm, 0);
    else ab.getChannelData(0).set(pcm);
    const src = ctx.createBufferSource();
    src.buffer = ab; src.connect(scr.aGain);
    const now = ctx.currentTime;
    if (!scr.aNext || scr.aNext < now || scr.aNext - now > 0.25) scr.aNext = now + 0.04;
    src.start(scr.aNext);
    scr.aNext += ab.duration;
  } catch {}
};
scr.audStop = () => {
  scr.aNext = 0; scr.aSt = null;
  if (scr.aAc) { try { scr.aAc.abort(); } catch {} scr.aAc = null; }
  const au = $("#s-aud");
  if (au) { try { au.pause(); } catch {} au.srcObject = null; }
  if (scr.aCtx) { try { scr.aCtx.close(); } catch {} scr.aCtx = null; scr.aGain = null; scr.aDest = null; }
};
scr.lanAudStart = async (k, gen) => {
  if (scr.aAc) { try { scr.aAc.abort(); } catch {} scr.aAc = null; }
  if (!k || k.via !== "lan" || scr.aud === "off" || (scr.dc && scr.dc.readyState === "open")) return;
  const ac = typeof AbortController === "function" ? new AbortController() : null;
  scr.aAc = ac;
  try {
    const r = await fetch(base(k) + "/screen-audio?mode=" + encodeURIComponent(scr.aud), { headers: { "X-KG-Token": k.token }, cache: "no-store", signal: ac ? ac.signal : undefined });
    if (!r.ok || !r.body) { const j = await r.json().catch(() => ({})); scr.audErr = j.error || "audio failed"; screenCtl(); return; }
    scr.audErr = ""; screenCtl();
    const rd = r.body.getReader();
    let buf = new Uint8Array(0);
    while (scr.aAc === ac && scr.gen === gen && scr.aud !== "off" && !(scr.dc && scr.dc.readyState === "open")) {
      const { value, done } = await rd.read();
      if (done) break;
      if (!value || !value.length) continue;
      const nb = new Uint8Array(buf.length + value.length); nb.set(buf); nb.set(value, buf.length); buf = nb;
      while (buf.length >= 4) {
        const len = ((buf[0] << 24) | (buf[1] << 16) | (buf[2] << 8) | buf[3]) >>> 0;
        if (!len || len > 65536) { buf = new Uint8Array(0); break; }
        if (buf.length < 4 + len) break;
        const pkt = buf.subarray(4, 4 + len); buf = buf.subarray(4 + len);
        if (pkt.length >= 2) {
          const hn = (pkt[0] << 8) | pkt[1];
          let hd = {}; try { hd = JSON.parse(new TextDecoder().decode(pkt.subarray(2, 2 + hn))); } catch {}
          if (hd.a && pkt.length > 2 + hn) scr.audPlay(hd.a, pkt.subarray(2 + hn));
        }
      }
    }
  } catch (e) { if (!ac || !ac.signal.aborted) { scr.audErr = "audio stalled"; screenCtl(); } }
  finally { if (scr.aAc === ac) scr.aAc = null; }
};
scr.lanParms = rtt => scr.q === "hd" ? [1280, 82] : scr.q === "sd" ? [720, 66] : scr.q === "low" ? [540, 52]
  : rtt < 110 ? [960, 78] : rtt < 250 ? [760, 68] : [600, 56];
scr.audErrText = e => e ? tc("scr.ae.", e.replace(/ /g, "_"), errText(e)) : "";
scr.setBoost = on => {
  scr.boost = !!on; scr.boostSt = scr.boost ? "asking" : "off";
  scr.noH264 = false; scr.hErrs = 0; actAt = Date.now();
  const isDc = !!(scr.dc && scr.dc.readyState === "open");
  if (isDc) {
    try { scr.dc.send(JSON.stringify({ t: "smooth", v: scr.boost })); } catch {}
    if (!scr.boost) toast("ok|" + t("scr.boostOff"));
  } else if (scr.ws && scr.ws.readyState === 1) {
    try { scr.ws.send(JSON.stringify(scr.liveMsg(true))); } catch {}
    toast("ok|" + t(scr.boost ? "scr.boostOn" : "scr.boostOff"));
  } else if (scr.on === cur) {
    screenStop(); screenStart();
    toast("ok|" + t(scr.boost ? "scr.boostOn" : "scr.boostOff"));
  } else {
    toast("ok|" + t(scr.boost ? "scr.boostOn" : "scr.boostOff"));
  }
  screenCtl();
};
scr.openQSheet = () => {
  sheet(`<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("sliders", t("scr.q.h"))}
    <div class="chips" style="gap:8px;justify-content:stretch">
      ${["auto", "hd", "sd", "low"].map(q => chipBtn(`data-sq="${q}" style="flex:1 1 calc(25% - 8px);min-width:64px"`, t("scr.q." + q), scr.q === q)).join("")}
      ${chipBtn(`data-sq-boost="1" style="flex:1 1 100%;min-height:46px;font-weight:600"`, `${ic("zap")} ${t("scr.boostShort")}`, scr.boost)}
    </div></div>`, (pop, done) => {
    pop.querySelectorAll("[data-sq]").forEach(btn => {
      btn.onclick = () => { scr.setQ(btn.dataset.sq); done(true); };
    });
    const bb = pop.querySelector("[data-sq-boost]");
    if (bb) bb.onclick = () => { scr.setBoost(!scr.boost); done(true); };
  });
};
scr.setQ = q => {
  scr.q = q; actAt = Date.now();
  try { localStorage.setItem("kg_scr_q", q); } catch {}
  if (scr.dc && scr.dc.readyState === "open") try { scr.dc.send(JSON.stringify({ t: "q", v: q })); } catch {}
  else if (scr.ws && scr.ws.readyState === 1) try { scr.ws.send(JSON.stringify(scr.liveMsg())); } catch {}
  else if (scr.on === cur && cur && cur.via === "lan" && scr.mAc) {
    try { scr.mAc.abort(); } catch {} scr.mAc = null;
  }
  screenCtl();
};
scr.setAud = m => {
  const next = m === "mic" ? "mic" : "off";
  if (next !== "off") scr.audUnlock();
  scr.aud = next; scr.audErr = ""; actAt = Date.now();
  if (scr.aAc) { try { scr.aAc.abort(); } catch {} scr.aAc = null; }
  if (next === "off") scr.audStop();
  screenCtl();
  if (scr.on !== cur) return;
  const canDc = scr.dc && scr.dc.readyState === "open" && (next === "off" || !scr.dcAud || scr.dcAud.includes("mic"));
  if (canDc) {
    try { scr.dc.send(JSON.stringify({ t: "aud", v: next })); return; } catch {}
  }
  if (scr.ws && scr.ws.readyState === 1 && !(scr.dc && scr.dc.readyState === "open")) {
    try { scr.ws.send(JSON.stringify(scr.liveMsg())); return; } catch {}
  }
  if (cur && cur.via === "lan" && !(scr.dc && scr.dc.readyState === "open")) {
    scr.lanAudStart(cur, scr.gen);
    if (typeof vcOk !== "function" || !vcOk(cur) || scr.noP2p === cur.id) return;
  }
  if (typeof vcOk === "function" && vcOk(cur)) screenStart();
};
scr.p2pStop = (tell) => {
  const me = scr.p2p, pc = scr.pc, dc = scr.dc;
  scr.p2p = null; scr.pc = null; scr.dc = null;
  if (dc) { try { if (tell && dc.readyState === "open") dc.send('{"t":"stop"}'); } catch {} try { dc.close(); } catch {} }
  if (pc) { try { pc.close(); } catch {} }
  if (tell && me && typeof vcApi === "function") vcApi(me, "/call", "POST", { op: "end", id: me.id, why: "hangup" }).catch(() => {});
};
scr.p2pStart = async (k, gen, alive, idle, dropFallback) => {
  if (scr.noP2p === k.id || !st || !st.scrRtc || typeof RTCPeerConnection !== "function" || typeof vcOk !== "function" || !vcOk(k)) return;
  if ((typeof vc !== "undefined" && vc) || (typeof earRtc !== "undefined" && earRtc) || (typeof CAM !== "undefined" && CAM.on())) return;
  const me = { k, via: vcOk.via(k), id: vcId() };
  scr.p2p = me; scr.dcMic = false; scr.dcAud = null;
  let up = false, idleT = null;
  const fail = (mark) => {
    clearInterval(idleT);
    const had = scr.p2p === me;
    if (had) scr.p2pStop(true);
    if (mark && !up) scr.noP2p = k.id;
    if (had && up && alive() && !idle()) setTimeout(() => { if (scr.gen === gen && alive()) screenStart(); }, 600);
  };
  try {
    const j = await vcApi(me, "/call?ice=1");
    if (!alive() || scr.p2p !== me) return scr.p2pStop(false);
    const pc = new RTCPeerConnection({ iceServers: j.ice || [], bundlePolicy: "max-bundle", rtcpMuxPolicy: "require" });
    scr.pc = pc;
    pc.addTransceiver("audio", { direction: "recvonly" });
    pc.ontrack = e => {
      if (!alive() || scr.p2p !== me || scr.aud !== "mic") return;
      const ms = e.streams[0] || new MediaStream([e.track]);
      scr.aSt = ms;
      const au = $("#s-aud"); if (au && au.srcObject !== ms) { au.srcObject = ms; try { au.play().catch(() => {}); } catch {} }
    };
    const dc = pc.createDataChannel("scr", { ordered: true });
    dc.binaryType = "arraybuffer"; scr.dc = dc;
    dc.onopen = () => {
      if (!alive() || scr.p2p !== me) return scr.p2pStop(true);
      scr.hErrs = 0;
      try {
        dc.send(JSON.stringify({ t: "codec", v: scr.wantCodec() }));
        if (scr.boost) dc.send(JSON.stringify({ t: "smooth", v: true }));
        if (scr.q !== "auto") dc.send(JSON.stringify({ t: "q", v: scr.q }));
        if (scr.aud === "mic") dc.send(JSON.stringify({ t: "aud", v: "mic" }));
      } catch {}
      idleT = setInterval(() => { if (!alive() || idle()) scr.p2pStop(true); }, 5000);
    };
    dc.onmessage = e => {
      if (!alive() || scr.p2p !== me) return;
      if (typeof e.data === "string") {
        try {
          const m = JSON.parse(e.data);
          if (m.t === "bye") { clearInterval(idleT); scr.p2pStop(false); }
          else if (m.t === "caps") { scr.dcAud = Array.isArray(m.aud) ? m.aud : null; scr.dcMic = !!(scr.dcAud && scr.dcAud.includes("mic")); }
          else if (m.t === "audSt") { if (m.mode === "mic") scr.dcMic = true; scr.audErr = m.ok ? "" : (m.err || ""); screenCtl(); }
          else if (m.t === "smoothSt") {
            scr.boostSt = m.st || (m.on ? "on" : "off");
            if (m.st === "asking") toast("info|" + t("scr.boostAsk"));
            else if (m.st === "on" && m.on) toast("ok|" + t("scr.boostOn"));
            else if (m.st === "denied") { scr.boost = false; scr.boostSt = "off"; toast("warn|" + errText("denied")); }
            else if (m.st === "off" && scr.boost) { scr.boost = false; }
            screenCtl();
          }
        } catch {}
        return;
      }
      if (!(e.data instanceof ArrayBuffer) || e.data.byteLength < 2) return;
      const d = new Uint8Array(e.data), n = (d[0] << 8) | d[1];
      let hd = {}; try { hd = JSON.parse(new TextDecoder().decode(d.subarray(2, 2 + n))); } catch {}
      if (hd.a && d.length > 2 + n) { scr.audPlay(hd.a, d.subarray(2 + n)); return; }
      if (hd.c === "h264" && d.length > 2 + n) {
        if (!up) { up = true; dropFallback(); }
        scr.h264Play(!!hd.k, d.subarray(2 + n));
        return;
      }
      if (d.length > 2 + n) {
        if (!up) { up = true; dropFallback(); }
        showFrame(scr.blobOf(d.subarray(2 + n)), -1);
      } else if (hd.err) { screenMsg(errText(hd.err)); screenOffErr(hd.err); }
    };
    dc.onclose = () => fail(false);
    pc.oniceconnectionstatechange = () => { if (pc.iceConnectionState === "failed" || pc.iceConnectionState === "closed") fail(true); };
    const off = await pc.createOffer();
    await pc.setLocalDescription({ type: off.type, sdp: scr.tuneSdp(off.sdp) });
    await new Promise(res => {
      if (pc.iceGatheringState === "complete") return res();
      const t = setTimeout(res, k.via === "lan" ? 1200 : 2500);
      let lanFast = null;
      pc.onicegatheringstatechange = () => { if (pc.iceGatheringState === "complete") { clearTimeout(t); clearTimeout(lanFast); res(); } };
      pc.onicecandidate = e => {
        if (!e.candidate) { clearTimeout(t); clearTimeout(lanFast); res(); }
        else if (k.via === "lan" && !lanFast) lanFast = setTimeout(() => { clearTimeout(t); res(); }, 350);
      };
    });
    if (!alive() || scr.p2p !== me) return scr.p2pStop(false);
    const body = { op: "offer", id: me.id, kind: "scr", sdp: pc.localDescription.sdp };
    if (scr.aud === "mic") body.aud = "mic";
    if (scr.boost) body.smooth = true;
    const r = await vcApi(me, "/call", "POST", body);
    let c = r.call, fails = 0;
    while (alive() && scr.p2p === me && !idle()) {
      if (!c || c.id !== me.id || c.st === "end") return fail(c && c.why === "old");
      if (c.st === "on" && c.sdp) { await pc.setRemoteDescription({ type: "answer", sdp: c.sdp }); return; }
      try { c = (await vcApi(me, `/call?id=${me.id}&st=ring`)).call; fails = 0; }
      catch { if (++fails > 2) return fail(true); await sleep(1000); }
    }
    scr.p2pStop(true);
  } catch (e) { fail(e && e.raw === "old"); }
};
function screenStop() {
  if (scr.rec) scr.rec.stop();   // saves what was recorded
  scr.gen++; clearInterval(scr.liveT); scr.liveT = null;
  if (scr.mAc) { try { scr.mAc.abort(); } catch {} scr.mAc = null; }
  scr.p2pStop(true); scr.audStop(); scr.h264Stop();
  // the phone stops capturing and drops its "parent is watching" notice now (0.9.60), not 20-45 s later
  const k = scr.k, ws = scr.ws; scr.k = null; scr.ws = null;
  if (ws) { try { ws.send('{"t":"stop"}'); } catch {} try { ws.close(1000); } catch {} }   // the worker tells the phone to stop
  else if (k && !(k === cur && kidOld("0.9.60"))) (k.via === "lan" ? fetch(base(k) + "/screen?stop=1", { headers: { "X-KG-Token": k.token }, cache: "no-store" }) : call(k, "/live", "POST", { stop: true })).catch(() => {});
  if (scr.url) { URL.revokeObjectURL(scr.url); scr.url = null; }
  scr.frames = []; scr.seq = 0; scr.msg = ""; scr.blob = null; scr.idle = false;
}
// Over the relay: one socket (0.9.61, docs/protocol.md "Screen socket"): frames are pushed as the phone sends them (only
// when the picture changed), taps go up the same socket. ~25x fewer billed requests than the /frame poll, and faster.
// Never opened / dropped before a frame (old self-hosted relay, the parent app's CSP before 0.9.61) -> the /frame poll.
scr.sock = (k, gen, alive, idle) => {
  if (scr.noWs || typeof WebSocket !== "function") return false;
  let ws, got = false;
  try { ws = new WebSocket(relayOf(k).replace(/^http/, "ws") + "/c/" + encodeURIComponent(k.id) + "/scr", ["kg", "kg." + k.token]); }
  catch { scr.noWs = true; return false; }
  ws.binaryType = "arraybuffer"; scr.ws = ws;
  screenMsg(t("scr.wait"));
  const say = () => { try { ws.send(JSON.stringify(scr.liveMsg())); } catch {} };
  ws.onopen = () => { scr.hErrs = 0; say(); scr.liveT = setInterval(() => { if (!alive() || idle()) return; say(); }, 15000); };
  ws.onmessage = e => {
    if (!alive() || !(e.data instanceof ArrayBuffer) || e.data.byteLength < 2) return;
    const d = new Uint8Array(e.data), n = (d[0] << 8) | d[1];
    let hd = {}; try { hd = JSON.parse(new TextDecoder().decode(d.subarray(2, 2 + n))); } catch {}
    if (hd.a && d.length > 2 + n) { scr.audPlay(hd.a, d.subarray(2 + n)); return; }
    if (hd.c === "h264" && d.length > 2 + n) { got = true; scr.h264Play(!!hd.k, d.subarray(2 + n)); return; }
    if (d.length > 2 + n) { got = true; showFrame(scr.blobOf(d.subarray(2 + n)), -1); }   // lag unknown here: the stat shows fps only
    else if (hd.err) { screenMsg(errText(hd.err)); screenOffErr(hd.err); }
  };
  ws.onclose = () => {
    if (scr.ws === ws) scr.ws = null;
    if (scr.gen !== gen || !alive() || (scr.dc && scr.dc.readyState === "open")) return;
    if (!got) scr.noWs = true;   // this relay / page can't: poll from now on
    clearInterval(scr.liveT); scr.liveT = null;
    setTimeout(() => { if (scr.gen === gen && alive()) screenStart(); }, got ? 1000 : 0);
  };
  return true;
};
// Push MJPEG over one LAN HTTP socket (multipart/x-mixed-replace, Content-Length parts): eliminates per-frame TCP/HTTP RTT.
// Conflates buffered frames inside one read so only the newest JPEG renders. Returns "fallback" on 404 (older kid APK).
scr.lanMjpeg = async (k, gen, isOn, idle) => {
  if (scr.noMjpeg === k.id || typeof AbortController !== "function") return "fallback";
  const [qm, qq] = scr.lanParms(80);
  const ac = new AbortController();
  scr.mAc = ac;
  let r;
  try {
    r = await fetch(base(k) + `/mjpeg?max=${qm}&q=${qq}`, { headers: { "X-KG-Token": k.token }, cache: "no-store", signal: ac.signal });
  } catch (e) {
    if (scr.mAc === ac) scr.mAc = null;
    if (ac.signal.aborted) return "aborted";
    return "error";
  }
  if (r.status === 404) { if (scr.mAc === ac) scr.mAc = null; scr.noMjpeg = k.id; return "fallback"; }
  if (!r.ok || !r.body || !(r.headers.get("Content-Type") || "").toLowerCase().includes("multipart/x-mixed-replace")) {
    if (scr.mAc === ac) scr.mAc = null;
    if (!r.ok) {
      const j = await r.json().catch(() => ({}));
      if (isOn()) { screenMsg(errText(j.error) || t("scr.cant")); screenOffErr(j.error); }
    }
    return r.status === 503 ? "retry" : "fallback";
  }
  const rd = r.body.getReader();
  const td = new TextDecoder();
  let buf = new Uint8Array(0), stallT = 0;
  const bumpStall = () => { clearTimeout(stallT); stallT = setTimeout(() => { try { ac.abort(); } catch {} }, 15000); };
  const findHdrEnd = a => {
    for (let i = 0; i + 3 < a.length; i++) {
      if (a[i] === 13 && a[i + 1] === 10 && a[i + 2] === 13 && a[i + 3] === 10) return i;
    }
    return -1;
  };
  try {
    bumpStall();
    while (scr.mAc === ac && isOn() && !idle()) {
      const { value, done } = await rd.read();
      if (done) break;
      if (!value || !value.length) continue;
      bumpStall();
      if (buf.length === 0) buf = value;
      else { const nb = new Uint8Array(buf.length + value.length); nb.set(buf); nb.set(value, buf.length); buf = nb; }
      let latest = null;
      while (buf.length >= 16) {
        const he = findHdrEnd(buf);
        if (he < 0) { if (buf.length > 4096) buf = new Uint8Array(0); break; }
        const hd = td.decode(buf.subarray(0, he));
        const m = hd.match(/Content-Length:\s*(\d+)/i);
        if (!m) { buf = buf.subarray(he + 4); continue; }
        const cl = +m[1];
        if (cl <= 0 || cl > 2 * 1024 * 1024) { buf = buf.subarray(he + 4); continue; }
        const start = he + 4, end = start + cl;
        if (buf.length < end) break;
        latest = buf.slice(start, end);
        let next = end;
        if (buf.length >= next + 2 && buf[next] === 13 && buf[next + 1] === 10) next += 2;
        buf = next >= buf.length ? new Uint8Array(0) : buf.subarray(next);
      }
      if (latest && scr.mAc === ac && isOn()) showFrame(new Blob([latest], { type: "image/jpeg" }), -1);
    }
  } catch (e) {
    if (!ac.signal.aborted && isOn()) screenMsg(t("scr.lost"));
    return ac.signal.aborted ? "aborted" : "error";
  } finally {
    clearTimeout(stallT);
    try { rd.cancel(); } catch {}
    if (scr.mAc === ac) scr.mAc = null;
  }
  return ac.signal.aborted ? "aborted" : "done";
};
function screenStart() {
  if (!cur || document.hidden || scr.on !== cur) return screenCtl();
  if (scr.aud !== "off") scr.audUnlock();
  const gen = ++scr.gen, k = cur; clearInterval(scr.liveT);
  if (scr.mAc) { try { scr.mAc.abort(); } catch {} scr.mAc = null; }
  scr.p2pStop(true);
  // a redraw of the tab (state changed) is not somebody watching: stay paused until a tap / key (they move actAt)
  if (scr.idle && Date.now() - actAt >= SCR_IDLE) { screenCtl(); return; }
  if (scr.idle) { scr.idle = false; screenCtl(); }
  // recording = somebody wants the picture: never idle
  const idle = () => { if (scr.rec || Date.now() - actAt < SCR_IDLE) return false; if (scr.gen === gen) screenIdle(); return true; };
  const img = $("#s-img"); if (img && scr.url) img.src = scr.url;
  screenMsg(scr.msg || t("connecting"));
  const alive = () => scr.gen === gen && tab === "screen";
  scr.k = k;
  let fails = 0, fbOn = true;   // fbOn: stops HTTP/WS fallback once direct P2P DataChannel delivers frames
  const dropFb = () => {
    fbOn = false; clearInterval(scr.liveT); scr.liveT = null;
    if (scr.mAc) { try { scr.mAc.abort(); } catch {} scr.mAc = null; }
    if (scr.aAc) { try { scr.aAc.abort(); } catch {} scr.aAc = null; }
    const w = scr.ws; scr.ws = null;
    if (w) { try { w.send('{"t":"stop"}'); } catch {} try { w.close(1000); } catch {} }
  };
  scr.p2pStart(k, gen, alive, idle, dropFb);
  if (k.via === "lan") {
    if (scr.aud !== "off") scr.lanAudStart(k, gen);
    (async () => {
    let lastRtt = 80;
    while (fbOn && alive() && !idle()) {
      if (scr.noMjpeg !== k.id) {
        const res = await scr.lanMjpeg(k, gen, () => fbOn && alive(), idle);
        if (!fbOn || !alive() || idle()) break;
        if (res === "aborted") continue;   // e.g. quality changed: reopen MJPEG immediately
        if (res === "retry" || res === "error") { await sleep(res === "error" ? 1200 : 800); continue; }
        if (res === "done") { await sleep(150); continue; }
      }
      const t0 = performance.now();
      try {
        const [qm, qq] = scr.lanParms(lastRtt);
        // a dead Wi-Fi link can hold the request open for minutes: give up after 12 s and ask again
        const r = await fetch(base(k) + `/screen?max=${qm}&q=${qq}&fmt=jpeg`, { headers: { "X-KG-Token": k.token }, cache: "no-store", signal: quick(12000) });
        if (!r.ok) { const j = await r.json().catch(() => ({}));
          if (j.error === "timeout" && fails < 3) { fails++; if (alive()) screenMsg(t("connecting")); await sleep(600 * 2 ** fails); continue; }   // 1.2 / 2.4 / 4.8 s
          if (alive()) { screenMsg(errText(j.error) || t("scr.cant")); screenOffErr(j.error); } await sleep(1500); continue; }
        const blob = await r.blob(); if (!fbOn || !alive()) break;
        lastRtt = performance.now() - t0;
        fails = 0; showFrame(blob, lastRtt);
      } catch { if (fbOn && alive()) screenMsg(t("scr.lost")); await sleep(2000); continue; }
      await sleep(Math.max(0, 1 - (performance.now() - t0)));   // yield once between back-to-back LAN fetches
    }
  })(); }
  else if (scr.sock(k, gen, () => fbOn && alive(), idle)) {}
  else {
    const ping = () => { if (fbOn) call(k, "/live", "POST", {}).catch(e => { if (fbOn && alive()) screenMsg(t("errX", e.message)); }); };
    ping(); scr.liveT = setInterval(ping, 10000);
    (async () => {
      screenMsg(t("scr.wait"));
      while (fbOn && alive() && !idle()) {
        try {
          const r = await fetch(base(k) + "/frame?after=" + scr.seq, { headers: { "X-KG-Token": k.token }, cache: "no-store", signal: quick(20000) });   // the worker answers within ~5 s
          if (!fbOn || !alive()) break;
          if (r.status === 204) { const e = r.headers.get("X-KG-Err");
            if (e === "timeout" && fails < 3) { fails++; screenMsg(t("scr.wait")); await sleep(600 * 2 ** fails); continue; }
            screenMsg(e ? errText(e) : scr.frames.length ? "" : t("scr.wait")); screenOffErr(e); await sleep(200); continue; }
          if (!r.ok) { const j = await r.json().catch(() => ({})); screenMsg(t("errX", j.error || "HTTP " + r.status)); await sleep(2000); continue; }
          const blob = await r.blob(); if (!fbOn || !alive()) break;
          scr.seq = +r.headers.get("X-KG-Seq") || scr.seq; fails = 0;
          showFrame(blob, +r.headers.get("X-KG-Age") || 0);
        } catch { if (fbOn && alive()) screenMsg(t("scr.retry")); await sleep(2000); }
      }
    })();
  }
}
// hidden page (tab in background, parent app paused): the poll timers skip their fetch; catch up at once when shown again
document.addEventListener("visibilitychange", () => { if (document.hidden) screenStop(); else { actAt = Date.now(); if (cur && tab === "screen") screenStart(); if (cur) refresh(); else if (ov) ovLoad(); } });

async function sendInput(o, show = m => toast("warn|" + m)) {
  if (scr.view || !cur || screenOff()) return false;
  if (scr.dc && scr.dc.readyState === "open") { try { scr.dc.send(JSON.stringify({ t: "in", i: o })); return true; } catch {} }
  if (scr.ws && scr.ws.readyState === 1) { try { scr.ws.send(JSON.stringify({ t: "in", i: o })); return true; } catch {} }
  try {
    let r;
    try { r = await call(cur, "/input", "POST", o); }
    catch (e) { if (cur.via !== "relay" || e.raw !== "not live") throw e; await call(cur, "/live", "POST", {}); r = await call(cur, "/input", "POST", o); }
    if (r.result && r.result !== "ok" && r.result !== "queued") { if (r.result === "screen off") screenOffErr("screen off"); show(errText(r.result)); return false; }
    return true;
  }
  catch (e) { toast("err|" + t("errX", e.message)); return false; }
}
// Screen off (state.screenOn false, or the phone answered "screen off"): lock every control, offer one "wake" button.
const screenOff = () => !viewDay && ((st && st.screenOn === false) || scr.off);
function screenOffErr(e) { if (e === "screen off" && !scr.off) { scr.off = true; screenCtl(); } }
function screenCtl() {
  const so = $("#s-off"); if (!so) return;
  const on = scr.on === cur;
  $("#s-start").hidden = on; $("#s-live").hidden = !on;
  const wr = $("#s-wrap"); if (wr) { wr.classList.toggle("fs", on && scr.fs); wr.classList.toggle("hud-hide", on && scr.fs && !scr.hud && scr.view); }
  const off = screenOff(), lock = off || scr.view || !on;
  so.hidden = !off; $("#s-box").classList.toggle("off", off);
  const si = $("#s-idle"); if (si) si.hidden = !scr.idle || off;
  const sv = $("#s-save"); if (sv) sv.disabled = !scrHasPic();
  const svf = $("#s-save-fs"); if (svf) svf.disabled = !scrHasPic();
  const fv = $("#s-fs-view"); if (fv) { const vh = ic(scr.view ? "eye" : "pointer"); fv.classList.toggle("on", scr.view); fv.setAttribute("aria-pressed", String(scr.view)); if (fv.innerHTML !== vh) fv.innerHTML = vh; }
  const fnav = $("#s-fs-nav"); if (fnav) fnav.hidden = scr.view || off;
  const fw = $("#s-fs-wake"); if (fw) fw.hidden = !off;
  const vw = $("#s-view"); if (vw && vw.checked !== scr.view) vw.checked = scr.view;
  const qHtml = `${scr.boost ? ic("zap") + " " : ""}${esc(t("scr.q." + scr.q))}`;
  const qTitle = scr.boost ? `${t("scr.q.h")}: ${t("scr.q." + scr.q)} · ${t("scr.boostShort")}` : `${t("scr.q.h")}: ${t("scr.q." + scr.q)}`;
  for (const qb of [$("#s-q-btn"), $("#s-fs-q")]) {
    if (!qb) continue;
    if (qb.innerHTML !== qHtml) qb.innerHTML = qHtml;
    qb.classList.toggle("on", scr.boost || scr.q === "hd");
    qb.setAttribute("aria-label", qTitle);
    qb.title = qTitle;
  }
  const canAud = (!st || st.scrAud) && typeof vcOk === "function" && vcOk(cur);
  const micOn = scr.aud === "mic", audTxt = t(micOn ? "cam.sndOff" : "cam.sndOn"), audIc = ic(micOn ? "mic" : "mic-off");
  for (const ab of [$("#s-aud-btn"), $("#s-fs-aud")]) {
    if (!ab) continue;
    ab.hidden = !canAud;
    if (ab.innerHTML !== audIc) ab.innerHTML = audIc;
    ab.classList.toggle("on", micOn);
    ab.setAttribute("aria-pressed", String(micOn));
    ab.setAttribute("aria-label", audTxt);
    ab.title = audTxt;
  }
  const ae = $("#s-aud-st");
  if (ae) {
    const msg = scr.aud === "off" || !canAud ? "" : scr.audErrText(scr.audErr);
    ae.textContent = msg; ae.hidden = !msg;
  }
  scr.recBtn();
  document.querySelectorAll("#s-btns button, #s-nav button, #s-act button").forEach(x => x.disabled = lock);
  $("#f-stxt").disabled = lock; $("#s-send").disabled = lock || !$("#f-stxt").value;
  if (off && on) actPaint();
}
// Start: auto-toggle View Only + enter Full Screen silently
scr.go = async () => {
  if (!cur) return;
  if (!(await onlineNow.gate("scr"))) return;
  scr.on = cur; scr.idle = false; scr.view = true; scr.fs = true; scr.hud = true; scr.aud = "off"; scr.noH264 = false; scr.hErrs = 0; actAt = Date.now();
  screenCtl(); screenStart();
};
scr.end = () => { scr.on = null; scr.fs = false; scr.hud = true; scr.boost = false; scr.boostSt = "off"; scr.aud = "off"; scr.audErr = ""; screenStop(); const img = $("#s-img"); if (img) img.removeAttribute("src"); screenMsg(""); screenStat(); screenCtl(); };

function screenTab(b) {
  b.innerHTML = `<div class="card"><div class="row"><h2 class="sp" style="margin:0">${ic("smartphone")} ${t("scr.h")}</h2>
</div>
    <div id="s-start" style="margin-top:10px"><p>${ic("eye")} ${t("scr.startP")}</p><button type="button" class="pri" id="s-go">${ic("play")} ${t("scr.start")}</button></div>
    <div id="s-live" hidden>
    <div class="row" style="margin-top:10px;gap:8px"><label class="row sp"><input type="checkbox" id="s-view" ${scr.view ? "checked" : ""}> ${ic("eye")} ${t("scr.view")}</label><button type="button" id="s-fs-open" class="sm">${ic("external-link")}</button><button type="button" id="s-stop" class="sm">${ic("square")} ${t("scr.stop")}</button></div>
    <div class="scr-live-bar">
      <button type="button" id="s-q-btn" class="sm" aria-haspopup="dialog" aria-label="${esc(t("scr.q.h"))}">${esc(t("scr.q." + scr.q))}</button>
      <button type="button" id="s-aud-btn" class="ic-only" aria-pressed="false" aria-label="${esc(t("cam.sndOn"))}">${ic("mic-off")}</button>
    </div>
    <div class="mute" id="s-aud-st" role="status" hidden style="margin-top:4px"></div>
    <audio id="s-aud" autoplay playsinline></audio>
    <div class="alert warn" id="s-off" hidden style="margin-top:10px">${ic("moon")}<span class="sp"><b>${t("so.h")}</b><br><span class="mute">${t("so.p")}</span></span><button type="button" id="wake" class="act pri"></button></div>
    <div class="alert info" id="s-idle" hidden style="margin-top:10px">${ic("pause")}<span class="sp">${t("scr.idle")}</span><button type="button" id="s-resume" class="pri">${ic("play")} ${t("scr.resume")}</button></div>
    <div id="s-wrap" class="scr-wrap">
      <div class="fs-top">
        <div class="fs-meta"><b>${esc(cur.name)}</b><span id="s-stat-fs" role="status">${t("connecting")}</span></div>
        <button type="button" id="s-fs-view" class="ic-only" aria-pressed="true" aria-label="${esc(t("scr.view"))}" title="${esc(t("scr.view"))}">${ic("eye")}</button>
        <button type="button" id="s-fs-min" class="ic-only" aria-label="${esc(t("close"))}" title="${esc(t("close"))}">${ic("chevron-down")}</button>
      </div>
      <div class="scr ${scr.view ? "view" : ""}" id="s-box" style="margin-top:10px"><img id="s-img" alt="${esc(t("scr.h"))}" draggable="false"><canvas id="s-cv" hidden></canvas><div class="scr-msg" id="s-msg"></div><svg class="gst" id="s-gst" aria-hidden="true"></svg></div>
      <div class="fs-bar">
        <button type="button" id="s-rec-fs" class="ic-only" aria-pressed="false" hidden></button>
        <button type="button" id="s-fs-q" aria-haspopup="dialog" aria-label="${esc(t("scr.q.h"))}"></button>
        <button type="button" id="s-fs-aud" class="ic-only" aria-pressed="false" aria-label="${esc(t("cam.sndOn"))}">${ic("mic-off")}</button>
        <span id="s-fs-nav" class="row" style="gap:6px;flex:none"><button type="button" data-key="back" class="ic-only" aria-label="${esc(t("back"))}">${ic("arrow-left")}</button><button type="button" data-key="home" class="ic-only" aria-label="${esc(t("key.home"))}">${ic("circle")}</button><button type="button" data-key="recents" class="ic-only" aria-label="${esc(t("key.recents"))}">${ic("square")}</button></span>
        <button type="button" id="s-fs-wake" class="ic-only" aria-label="${esc(t("wake.done").split(" ")[0])}" title="${esc(t("wake.done").split(" ")[0])}" hidden>${ic("sun")}</button>
        <button type="button" id="s-save-fs" class="ic-only" aria-label="${esc(t("scr.save"))}" disabled>${ic("download")}</button>
        <button type="button" id="s-fs-stop" class="bad ic-only" aria-label="${esc(t("scr.stop"))}" title="${esc(t("scr.stop"))}">${ic("square")}</button>
      </div>
    </div>
    <div class="snav" id="s-nav" role="group" aria-label="${esc(t("key.nav"))}"><button data-key="back" aria-label="${esc(t("back"))}" title="${esc(t("back"))}">${ic("arrow-left")}</button><button data-key="home" aria-label="${esc(t("key.home"))}" title="${esc(t("key.home"))}">${ic("circle")}</button><button data-key="recents" aria-label="${esc(t("key.recents"))}" title="${esc(t("key.recents"))}">${ic("square")}</button></div>
    <div class="row" style="margin:6px 0;gap:6px"><span class="mute sp" id="s-stat"></span><button type="button" id="s-rec" class="sm" aria-pressed="false" disabled hidden></button><button type="button" id="s-save" class="sm" disabled>${ic("download")} ${t("scr.save")}</button></div>
    <div class="spad" id="s-btns">
      <div class="swp" role="group" aria-label="${esc(t("swp.h"))}"><span class="slab2">${t("swp.h")}</span>
        <button data-sw="up" class="u" aria-label="${esc(t("swp.up"))}" title="${esc(t("swp.up"))}">${ic("arrow-up")}</button>
        <button data-sw="left" class="l" aria-label="${esc(t("swp.left"))}" title="${esc(t("swp.left"))}">${ic("arrow-left")}</button>
        <button data-sw="right" class="r" aria-label="${esc(t("swp.right"))}" title="${esc(t("swp.right"))}">${ic("arrow-right")}</button>
        <button data-sw="down" class="d" aria-label="${esc(t("swp.down"))}" title="${esc(t("swp.down"))}">${ic("arrow-down")}</button></div>
      <div class="keys"><button data-key="notifications">${ic("bell")} ${t("key.notif")}</button><button data-key="quick">${ic("sliders")} ${t("key.quick")}</button><button data-key="lock">${ic("lock")} ${t("lockScr")}</button></div></div>
    <div class="row" style="margin-top:10px"><input id="f-stxt" class="sp" placeholder="${esc(t("scr.typePh"))}" aria-label="${esc(t("scr.typePh"))}"><button id="s-send" class="pri">${ic("send")} ${t("scr.sendTxt")}</button></div>
    ${chipRow([
      `<button type="button" id="s-paste">${ic("clipboard-paste")} ${t("key.paste")}</button>`,
      `<button type="button" data-key="backspace">${ic("arrow-left")} ${t("key.bs")}</button>`,
      `<button type="button" data-key="enter">${ic("check")} ${t("key.enter")}</button>`,
      `<button type="button" data-key="volDown">${ic("minus")} ${t("key.vol")}</button>`,
      `<button type="button" data-key="volMute">${ic("mic-off")} ${t("key.mute")}</button>`,
      `<button type="button" data-key="volUp">${ic("plus")} ${t("key.vol")}</button>`,
    ], { id: "s-act", scroll: true, style: "margin-top:6px" })}
    <div class="mute" id="s-terr" role="status" style="margin-top:4px"></div>
    <p class="mute">${ic("pointer")} ${t("scr.tip")}</p></div></div>`;
  const box = $("#s-box"), img = $("#s-img"), cv = $("#s-cv");
  $("#s-view").onchange = e => { scr.view = e.target.checked; box.classList.toggle("view", scr.view); screenCtl(); };
  $("#s-fs-open").onclick = () => { scr.fs = true; scr.hud = true; screenCtl(); };
  $("#s-fs-min").onclick = () => { scr.fs = false; scr.hud = true; screenCtl(); };
  $("#s-fs-stop").onclick = scr.end;
  $("#s-fs-view").onclick = () => { scr.view = !scr.view; scr.hud = true; box.classList.toggle("view", scr.view); screenCtl(); };
  $("#s-q-btn").onclick = scr.openQSheet;
  $("#s-fs-q").onclick = scr.openQSheet;
  $("#s-aud-btn").onclick = () => scr.setAud(scr.aud === "mic" ? "off" : "mic");
  $("#s-fs-aud").onclick = () => scr.setAud(scr.aud === "mic" ? "off" : "mic");
  $("#s-rec-fs").onclick = scr.recToggle;
  $("#s-save-fs").onclick = () => $("#s-save").click();
  $("#s-fs-wake").onclick = () => $("#wake").click();
  box.addEventListener("click", e => { if (scr.fs && scr.view && !e.target.closest("button")) { scr.hud = !scr.hud; screenCtl(); } });
  // quick buttons: work even when the picture lags (a tap on a 2-fps picture lands in the wrong place). Swipes stay away
  // from the screen edges, where Android opens the shade / back gesture instead.
  const SW = { up: [.5, .72, .5, .28], down: [.5, .28, .5, .72], left: [.82, .5, .18, .5], right: [.18, .5, .82, .5] };
  const flash = x => { x.classList.add("sent"); setTimeout(() => x.classList.remove("sent"), 450); };
  document.querySelectorAll("#s-btns [data-key], #s-nav [data-key], #s-fs-nav [data-key], #s-act [data-key]").forEach(x => { x.onclick = () => { flash(x); sendInput({ type: "key", key: x.dataset.key }); }; });
  const pb = $("#s-paste");
  if (pb) pb.onclick = async () => {
    let txt = $("#f-stxt") ? $("#f-stxt").value : "";
    if (!txt && navigator.clipboard && navigator.clipboard.readText) try { txt = await navigator.clipboard.readText(); } catch {}
    flash(pb); sendInput({ type: "key", key: "paste", ...(txt ? { text: txt } : {}) });
  };
  // gesture preview: an arrow on the picture shows exactly what the phone will replay (start -> end, straight line),
  // white while dragging, amber while sending, green when the phone answered, red on failure / cancel
  const gst = $("#s-gst"); let gstT = 0;
  const arrow = (a, z, cls, label = "") => {
    clearTimeout(gstT); const el = scrEl(); if (!el || (el === img ? !img.src : !cv.width)) return;
    const ir = el.getBoundingClientRect(), br = box.getBoundingClientRect();
    const P = f => [ir.left - br.left + f.x * ir.width, ir.top - br.top + f.y * ir.height];
    const [x1, y1] = P(a), [x2, y2] = P(z), g = Math.atan2(y2 - y1, x2 - x1), h = 16;
    const head = d => `${(x2 - h * Math.cos(g + d)).toFixed(1)} ${(y2 - h * Math.sin(g + d)).toFixed(1)}`;
    const tx = Math.min(br.width - 70, Math.max(6, x2 + 10)), ty = Math.min(br.height - 8, Math.max(16, y2 - 12));
    gst.setAttribute("viewBox", `0 0 ${br.width} ${br.height}`); gst.setAttribute("class", "gst " + cls);
    gst.innerHTML = `<line x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}"/><path d="M${head(.5)}L${x2} ${y2}L${head(-.5)}"/><circle cx="${x1}" cy="${y1}" r="7"/>${label ? `<text x="${tx}" y="${ty}">${esc(label)}</text>` : ""}`;
  };
  const gstClear = (ms = 0) => { clearTimeout(gstT); gstT = setTimeout(() => { gst.innerHTML = ""; gst.setAttribute("class", "gst"); }, ms); };
  const replay = async (o, a, z) => {
    arrow(a, z, "send", t("swp.sending"));
    const ok = await sendInput(o);
    arrow(a, z, ok ? "ok" : "bad", ok ? "" : t("swp.fail")); gstClear(ok ? 1200 : 2500);
  };
  const swOf = k => { const [x1, y1, x2, y2] = SW[k]; return [{ x: x1, y: y1 }, { x: x2, y: y2 }]; };
  $("#s-btns").querySelectorAll("[data-sw]").forEach(x => {
    const show = () => { if (!x.disabled && !gst.classList.contains("send")) arrow(...swOf(x.dataset.sw), "hint"); };
    const hide = () => { if (gst.classList.contains("hint")) gstClear(); };
    x.onmouseenter = show; x.onfocus = show; x.onmouseleave = hide; x.onblur = hide;
    x.onclick = () => { const [a, z] = swOf(x.dataset.sw); flash(x); replay({ type: "swipe", x1: a.x, y1: a.y, x2: z.x, y2: z.y, ms: 260 }, a, z); };
  });
  const tx = $("#f-stxt"), terr = $("#s-terr");
  const send = async () => {
    const v = tx.value; if (!v || screenOff() || scr.view) return;
    terr.textContent = "";
    const ok = await sendInput({ type: "text", text: v }, m => { terr.innerHTML = `${ic("triangle-alert")} ${esc(m)}`; });
    if (ok) { tx.value = ""; screenCtl(); }   // keep the text when it did not arrive, so it can be sent again
  };
  tx.oninput = () => { terr.textContent = ""; screenCtl(); };
  tx.onkeydown = e => { if (e.key === "Enter" && !e.isComposing) { e.preventDefault(); send(); } };
  $("#s-send").onclick = send;
  $("#s-resume").onclick = () => screenStart();
  $("#s-go").onclick = scr.go; $("#s-stop").onclick = scr.end; $("#s-rec").onclick = scr.recToggle;
  // keeps the frame on screen now (a later frame replaces scr.blob / #s-cv, not this copy)
  $("#s-save").onclick = () => {
    const d = new Date(), p = n => String(n).padStart(2, "0");
    const fn = `kidguard-${(cur && cur.name || "kid").replace(/[^\p{L}\p{N}_-]+/gu, "_").slice(0, 30)}-${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}.jpg`;
    if (scr.h264Has && cv && !cv.hidden && cv.width) {
      cv.toBlob(b => { if (b) { fxSave(b, fn); toast("ok|" + t("scr.saved")); } }, "image/jpeg", 0.92);
      return;
    }
    const b = scr.blob; if (!b) return;
    fxSave(b, fn); toast("ok|" + t("scr.saved"));
  };
  $("#wake").onclick = () => act("wake", () => cmd({ type: "wake" }, t("wake.done"), false));
  screenCtl();
  let down = null;
  const frac = (e, r) => ({ x: Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)), y: Math.min(1, Math.max(0, (e.clientY - r.top) / r.height)) });
  const outside = (e, r) => e.clientX < r.left - 4 || e.clientX > r.right + 4 || e.clientY < r.top - 4 || e.clientY > r.bottom + 4;
  const bindPtr = el => {
    if (!el) return;
    el.addEventListener("pointerdown", e => { if (scr.view || screenOff() || (el === img ? !img.src : !cv.width)) return; e.preventDefault(); el.setPointerCapture(e.pointerId); down = { px: e.clientX, py: e.clientY, t: performance.now(), mt: 0, r: el.getBoundingClientRect() }; });
    el.addEventListener("contextmenu", e => e.preventDefault());
    el.addEventListener("pointercancel", () => { down = null; gstClear(); });
    el.addEventListener("pointermove", e => {
      if (!down) return; const d = down;
      if (!d.mt) { if (Math.hypot(e.clientX - d.px, e.clientY - d.py) < 12) return; d.mt = performance.now(); }   // speed: first move .. last move (not the hold before or a pause before letting go)
      d.lt = performance.now();
      const a = frac({ clientX: d.px, clientY: d.py }, d.r), z = frac(e, d.r);
      outside(e, d.r) ? arrow(a, z, "cancel", t("swp.cancel")) : arrow(a, z, "drag", t("swp.release"));
    });
    el.addEventListener("pointerup", e => {
      if (!down) return; const d = down; down = null;
      const now = performance.now(), dur = now - d.t, dist = Math.hypot(e.clientX - d.px, e.clientY - d.py);
      const a = frac({ clientX: d.px, clientY: d.py }, d.r), z = frac(e, d.r);
      if (dist >= 12 && outside(e, d.r)) { arrow(a, z, "cancel", t("swp.cancelled")); gstClear(900); return; }
      if (dist < 12) {
        const dot = document.createElement("div"); dot.className = "tap"; const br = box.getBoundingClientRect();
        dot.style.left = (e.clientX - br.left) + "px"; dot.style.top = (e.clientY - br.top) + "px"; box.appendChild(dot); setTimeout(() => dot.remove(), 600);
        sendInput({ type: dur > 500 ? "long" : "tap", x: +a.x.toFixed(4), y: +a.y.toFixed(4) });
      } else replay({ type: "swipe", x1: +a.x.toFixed(4), y1: +a.y.toFixed(4), x2: +z.x.toFixed(4), y2: +z.y.toFixed(4), ms: Math.round(Math.min(3000, Math.max(80, (d.lt || now) - (d.mt || d.t)))) }, a, z);
    });
  };
  bindPtr(img); bindPtr(cv);
  screenStart();
}
