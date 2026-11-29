// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// --- live screen + remote control -------------------------------------------
// Runs independently of the 4 s state poll (refresh() never redraws the screen tab).
// on: the kid the parent pressed "Start viewing" for (owner 2026-11-20: opening the tab must not start it; leaving the tab ends it)
// k: the kid frames are being asked from now (screenStop tells that phone to stop at once)
const scr = { rec: null, gen: 0, url: null, seq: 0, frames: [], lat: 0, liveT: null, view: true, fs: false, hud: true, err: "", msg: "", off: false, blob: null, idle: false, on: null, k: null, pc: null, dc: null, p2p: null, noP2p: "" };   // off: the last frame answer was "screen off"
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
  el.textContent = scr.frames.length ? t("scr.watching") + " · " + (st => scr.lat < 0 ? st.split(" · ")[0] : st)(t("scr.stat", fps.toLocaleString(lang, { maximumFractionDigits: 1, minimumFractionDigits: 1 }), Math.round(scr.lat))) : "";
  const fsEl = $("#s-stat-fs"); if (fsEl) fsEl.textContent = el.textContent || t("connecting");
}
function showFrame(blob, lat) {
  const old = scr.url; scr.url = URL.createObjectURL(blob);
  const img = $("#s-img"); if (img) img.src = scr.url;
  if (old) URL.revokeObjectURL(old);
  if (!scr.blob) { scr.blob = blob; screenCtl(); } else scr.blob = blob;
  scr.recDraw();
  scr.lat = lat; scr.frames.push(performance.now()); screenMsg(""); screenStat(); if (scr.off) { scr.off = false; screenCtl(); }
}
// Record (vrec, call.js): each frame is drawn on a canvas, the canvas stream is recorded; stops with the viewing (file saved then)
scr.recDraw = () => {   // from the <img> (already decoded for the screen), not the blob again
  const r = scr.rec, img = $("#s-img"); if (!r || !img) return;
  img.decode().then(() => { if (scr.rec === r && img.naturalWidth) r.cx.drawImage(img, 0, 0, r.cv.width, r.cv.height); }).catch(() => {});
}
scr.recBtn = () => {
  const b = $("#s-rec"), fb = $("#s-rec-fs");
  const dis = !scr.rec && !(scr.blob && scr.on === cur && !scr.idle);
  const h = `${ic(scr.rec ? "square" : "circle")} ${scr.rec ? t("rec.on", vrec.mm(Date.now() - scr.rec.t0)) : t("rec.start")}`;
  if (b) { b.hidden = !vrec.can(true); b.disabled = dis; b.setAttribute("aria-pressed", String(!!scr.rec)); if (b.innerHTML !== h) b.innerHTML = h; }
  if (fb) { fb.hidden = !vrec.can(true); fb.disabled = dis; fb.setAttribute("aria-pressed", String(!!scr.rec)); fb.classList.toggle("bad", !!scr.rec); fb.innerHTML = ic(scr.rec ? "square" : "circle"); }
}
scr.recToggle = async () => {
  if (scr.rec) return scr.rec.stop();
  if (!scr.blob || scr.on !== cur || !vrec.can(true)) return;
  const img = $("#s-img"); if (!img) return;
  try { await img.decode(); } catch {}
  if (!img.naturalWidth || scr.rec) return;
  const cv = document.createElement("canvas"); cv.width = img.naturalWidth; cv.height = img.naturalHeight;
  const cx = cv.getContext("2d"); cx.drawImage(img, 0, 0);
  const r = vrec.start(cv.captureStream(10), vrec.name(cur, "screen"), () => { if (scr.rec === o) scr.rec = null; clearInterval(o.tick); scr.recBtn(); });
  if (!r) return;
  const o = Object.assign(r, { cv, cx, tick: setInterval(scr.recBtn, 1000) });
  scr.rec = o; actAt = Date.now(); scr.recBtn();
}
scr.blobOf = d => new Blob([d], { type: d[0] === 0x52 && d[1] === 0x49 ? "image/webp" : "image/jpeg" });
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
  scr.p2p = me;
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
    const pc = new RTCPeerConnection({ iceServers: j.ice || [] });
    scr.pc = pc;
    const dc = pc.createDataChannel("scr", { ordered: false, maxRetransmits: 0 });
    dc.binaryType = "arraybuffer"; scr.dc = dc;
    dc.onopen = () => {
      if (!alive() || scr.p2p !== me) return scr.p2pStop(true);
      idleT = setInterval(() => { if (!alive() || idle()) scr.p2pStop(true); }, 5000);
    };
    dc.onmessage = e => {
      if (!alive() || scr.p2p !== me) return;
      if (typeof e.data === "string") {
        try { if (JSON.parse(e.data).t === "bye") { clearInterval(idleT); scr.p2pStop(false); } } catch {}
        return;
      }
      if (!(e.data instanceof ArrayBuffer) || e.data.byteLength < 2) return;
      const d = new Uint8Array(e.data), n = (d[0] << 8) | d[1];
      let hd = {}; try { hd = JSON.parse(new TextDecoder().decode(d.subarray(2, 2 + n))); } catch {}
      if (d.length > 2 + n) {
        if (!up) { up = true; dropFallback(); }
        showFrame(scr.blobOf(d.subarray(2 + n)), -1);
      } else if (hd.err) { screenMsg(errText(hd.err)); screenOffErr(hd.err); }
    };
    dc.onclose = () => fail(false);
    pc.oniceconnectionstatechange = () => { if (pc.iceConnectionState === "failed" || pc.iceConnectionState === "closed") fail(true); };
    const off = await pc.createOffer();
    await pc.setLocalDescription(off);
    await new Promise(res => {
      if (pc.iceGatheringState === "complete") return res();
      const t = setTimeout(res, 2500);
      pc.onicegatheringstatechange = () => { if (pc.iceGatheringState === "complete") { clearTimeout(t); res(); } };
      pc.onicecandidate = e => { if (!e.candidate) { clearTimeout(t); res(); } };
    });
    if (!alive() || scr.p2p !== me) return scr.p2pStop(false);
    const r = await vcApi(me, "/call", "POST", { op: "offer", id: me.id, kind: "scr", sdp: pc.localDescription.sdp });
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
  scr.p2pStop(true);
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
  const say = () => { try { ws.send('{"t":"live"}'); } catch {} };
  ws.onopen = () => { say(); scr.liveT = setInterval(() => { if (!alive() || idle()) return; say(); }, 15000); };
  ws.onmessage = e => {
    if (!alive() || !(e.data instanceof ArrayBuffer) || e.data.byteLength < 2) return;
    const d = new Uint8Array(e.data), n = (d[0] << 8) | d[1];
    let hd = {}; try { hd = JSON.parse(new TextDecoder().decode(d.subarray(2, 2 + n))); } catch {}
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
function screenStart() {
  if (!cur || document.hidden || scr.on !== cur) return screenCtl();
  const gen = ++scr.gen, k = cur; clearInterval(scr.liveT);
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
    const w = scr.ws; scr.ws = null;
    if (w) { try { w.send('{"t":"stop"}'); } catch {} try { w.close(1000); } catch {} }
  };
  scr.p2pStart(k, gen, alive, idle, dropFb);
  if (k.via === "lan") (async () => {
    while (fbOn && alive() && !idle()) {
      const t0 = performance.now();
      try {
        // a dead Wi-Fi link can hold the request open for minutes: give up after 12 s and ask again
        const r = await fetch(base(k) + "/screen?max=540&q=45&fmt=webp", { headers: { "X-KG-Token": k.token }, cache: "no-store", signal: quick(12000) });
        if (!r.ok) { const j = await r.json().catch(() => ({}));
          if (j.error === "timeout" && fails < 3) { fails++; if (alive()) screenMsg(t("connecting")); await sleep(600 * 2 ** fails); continue; }   // 1.2 / 2.4 / 4.8 s
          if (alive()) { screenMsg(errText(j.error) || t("scr.cant")); screenOffErr(j.error); } await sleep(1500); continue; }
        const blob = await r.blob(); if (!fbOn || !alive()) break;
        fails = 0; showFrame(blob, performance.now() - t0);
      } catch { if (fbOn && alive()) screenMsg(t("scr.lost")); await sleep(2000); continue; }
      await sleep(Math.max(0, 35 - (performance.now() - t0)));   // fast LAN streaming (~12+ fps); phone pacing controls ceiling
    }
  })();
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
  const sv = $("#s-save"); if (sv) sv.disabled = !scr.blob;
  const svf = $("#s-save-fs"); if (svf) svf.disabled = !scr.blob;
  const fv = $("#s-fs-view"); if (fv) { fv.classList.toggle("on", scr.view); fv.setAttribute("aria-pressed", String(scr.view)); fv.innerHTML = `${ic(scr.view ? "eye" : "pointer")} ${t("scr.view")}`; }
  const fnav = $("#s-fs-nav"); if (fnav) fnav.hidden = scr.view || off;
  const fw = $("#s-fs-wake"); if (fw) fw.hidden = !off;
  const vw = $("#s-view"); if (vw && vw.checked !== scr.view) vw.checked = scr.view;
  scr.recBtn();
  document.querySelectorAll("#s-btns button, #s-nav button").forEach(x => x.disabled = lock);
  $("#f-stxt").disabled = lock; $("#s-send").disabled = lock || !$("#f-stxt").value;
  if (off && on) actPaint();
}
// Start: auto-toggle View Only + enter Full Screen; only prompt when showWatching is explicitly on
scr.go = async () => {
  if (!cur) return;
  if (!(await onlineNow.gate("scr"))) return;
  const r = (edit || (st && st.rules) || {}), notify = r.showWatching === true;
  if (notify && !(await ask(t("scr.ask"), t("scr.start")))) return;
  scr.on = cur; scr.idle = false; scr.view = true; scr.fs = true; scr.hud = true; actAt = Date.now(); screenCtl(); screenStart();
};
scr.end = () => { scr.on = null; scr.fs = false; scr.hud = true; screenStop(); const img = $("#s-img"); if (img) img.removeAttribute("src"); screenMsg(""); screenStat(); screenCtl(); };

function screenTab(b) {
  b.innerHTML = `<div class="card"><div class="row"><h2 class="sp" style="margin:0">${ic("smartphone")} ${t("scr.h")}</h2>
</div>
    <div id="s-start" style="margin-top:10px"><p>${ic("eye")} ${t("scr.startP")}</p>${edit && edit.showWatching ? `<p class="mute">${ic("bell")} ${t("scr.startN")}</p>` : ""}<button type="button" class="pri" id="s-go">${ic("play")} ${t("scr.start")}</button></div>
    <div id="s-live" hidden>
    <div class="row" style="margin-top:10px;gap:8px"><label class="row sp"><input type="checkbox" id="s-view" ${scr.view ? "checked" : ""}> ${ic("eye")} ${t("scr.view")}</label><button type="button" id="s-fs-open" class="sm">${ic("external-link")}</button><button type="button" id="s-stop" class="sm">${ic("square")} ${t("scr.stop")}</button></div>
    <div class="alert warn" id="s-off" hidden style="margin-top:10px">${ic("moon")}<span class="sp"><b>${t("so.h")}</b><br><span class="mute">${t("so.p")}</span></span><button type="button" id="wake" class="act pri"></button></div>
    <div class="alert info" id="s-idle" hidden style="margin-top:10px">${ic("pause")}<span class="sp">${t("scr.idle")}</span><button type="button" id="s-resume" class="pri">${ic("play")} ${t("scr.resume")}</button></div>
    <div id="s-wrap" class="scr-wrap">
      <div class="fs-top">
        <div class="fs-meta"><b>${esc(cur.name)}</b><span id="s-stat-fs" role="status">${t("connecting")}</span></div>
        <button type="button" id="s-fs-view" aria-pressed="true">${ic("eye")} ${t("scr.view")}</button>
        <button type="button" id="s-fs-min" class="ic-only" aria-label="${esc(t("close"))}" title="${esc(t("close"))}">${ic("chevron-down")}</button>
      </div>
      <div class="scr ${scr.view ? "view" : ""}" id="s-box" style="margin-top:10px"><img id="s-img" alt="${esc(t("scr.h"))}" draggable="false"><div class="scr-msg" id="s-msg"></div><svg class="gst" id="s-gst" aria-hidden="true"></svg></div>
      <div class="fs-bar">
        <span id="s-fs-nav" class="row" style="gap:6px"><button type="button" data-key="back" class="ic-only" aria-label="${esc(t("back"))}">${ic("arrow-left")}</button><button type="button" data-key="home" class="ic-only" aria-label="${esc(t("key.home"))}">${ic("circle")}</button><button type="button" data-key="recents" class="ic-only" aria-label="${esc(t("key.recents"))}">${ic("square")}</button></span>
        <button type="button" id="s-fs-wake" hidden>${ic("sun")} ${t("wake.done").split(" ")[0]}</button>
        <button type="button" id="s-rec-fs" class="ic-only" aria-pressed="false" hidden></button>
        <button type="button" id="s-save-fs" class="ic-only" aria-label="${esc(t("scr.save"))}" disabled>${ic("download")}</button>
        <button type="button" id="s-fs-stop" class="bad">${ic("square")} ${t("scr.stop")}</button>
      </div>
    </div>
    <div class="snav" id="s-nav" role="group" aria-label="${esc(t("key.nav"))}"><button data-key="back" aria-label="${esc(t("back"))}" title="${esc(t("back"))}">${ic("arrow-left")}</button><button data-key="home" aria-label="${esc(t("key.home"))}" title="${esc(t("key.home"))}">${ic("circle")}</button><button data-key="recents" aria-label="${esc(t("key.recents"))}" title="${esc(t("key.recents"))}">${ic("square")}</button></div>
    <div class="row" style="margin:4px 0;flex-wrap:wrap;gap:6px"><span class="mute sp" id="s-stat" style="flex-basis:100%"></span><button type="button" id="s-rec" class="sm" aria-pressed="false" disabled hidden></button><button type="button" id="s-save" class="sm" disabled>${ic("download")} ${t("scr.save")}</button></div>
    <div class="spad" id="s-btns">
      <div class="swp" role="group" aria-label="${esc(t("swp.h"))}"><span class="slab2">${t("swp.h")}</span>
        <button data-sw="up" class="u" aria-label="${esc(t("swp.up"))}" title="${esc(t("swp.up"))}">${ic("arrow-up")}</button>
        <button data-sw="left" class="l" aria-label="${esc(t("swp.left"))}" title="${esc(t("swp.left"))}">${ic("arrow-left")}</button>
        <button data-sw="right" class="r" aria-label="${esc(t("swp.right"))}" title="${esc(t("swp.right"))}">${ic("arrow-right")}</button>
        <button data-sw="down" class="d" aria-label="${esc(t("swp.down"))}" title="${esc(t("swp.down"))}">${ic("arrow-down")}</button></div>
      <div class="keys"><button data-key="notifications">${ic("bell")} ${t("key.notif")}</button><button data-key="quick">${ic("sliders")} ${t("key.quick")}</button><button data-key="lock">${ic("lock")} ${t("lockScr")}</button></div></div>
    <div class="row" style="margin-top:10px"><input id="f-stxt" class="sp" placeholder="${esc(t("scr.typePh"))}" aria-label="${esc(t("scr.typePh"))}"><button id="s-send" class="pri">${ic("send")} ${t("scr.sendTxt")}</button></div>
    <div class="mute" id="s-terr" role="status" style="margin-top:4px"></div>
    <p class="mute">${ic("pointer")} ${t("scr.tip")}</p></div>
    <label class="row" style="margin-top:10px"><input type="checkbox" id="f-sw" ${edit && edit.showWatching ? "checked" : ""}><span>${ic("bell")} ${t("scr.notify")}</span></label></div>`;
  $("#f-sw").onchange = e => { if (!edit) return; edit.showWatching = e.target.checked; changed(); };
  const box = $("#s-box"), img = $("#s-img");
  $("#s-view").onchange = e => { scr.view = e.target.checked; box.classList.toggle("view", scr.view); screenCtl(); };
  $("#s-fs-open").onclick = () => { scr.fs = true; scr.hud = true; screenCtl(); };
  $("#s-fs-min").onclick = () => { scr.fs = false; scr.hud = true; screenCtl(); };
  $("#s-fs-stop").onclick = scr.end;
  $("#s-fs-view").onclick = () => { scr.view = !scr.view; scr.hud = true; box.classList.toggle("view", scr.view); screenCtl(); };
  $("#s-rec-fs").onclick = scr.recToggle;
  $("#s-save-fs").onclick = () => $("#s-save").click();
  $("#s-fs-wake").onclick = () => $("#wake").click();
  box.addEventListener("click", e => { if (scr.fs && scr.view && !e.target.closest("button")) { scr.hud = !scr.hud; screenCtl(); } });
  // quick buttons: work even when the picture lags (a tap on a 2-fps picture lands in the wrong place). Swipes stay away
  // from the screen edges, where Android opens the shade / back gesture instead.
  const SW = { up: [.5, .72, .5, .28], down: [.5, .28, .5, .72], left: [.82, .5, .18, .5], right: [.18, .5, .82, .5] };
  const flash = x => { x.classList.add("sent"); setTimeout(() => x.classList.remove("sent"), 450); };
  document.querySelectorAll("#s-btns [data-key], #s-nav [data-key], #s-fs-nav [data-key]").forEach(x => { x.onclick = () => { flash(x); sendInput({ type: "key", key: x.dataset.key }); }; });
  // gesture preview: an arrow on the picture shows exactly what the phone will replay (start -> end, straight line),
  // white while dragging, amber while sending, green when the phone answered, red on failure / cancel
  const gst = $("#s-gst"); let gstT = 0;
  const arrow = (a, z, cls, label = "") => {
    clearTimeout(gstT); if (!img.src) return;
    const ir = img.getBoundingClientRect(), br = box.getBoundingClientRect();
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
  // keeps the frame on screen now (a later frame replaces scr.blob, not this copy)
  $("#s-save").onclick = () => { const b = scr.blob; if (!b) return; const d = new Date(), p = n => String(n).padStart(2, "0");
    fxSave(b, `kidguard-${(cur && cur.name || "kid").replace(/[^\p{L}\p{N}_-]+/gu, "_").slice(0, 30)}-${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}.jpg`); toast("ok|" + t("scr.saved")); };
  $("#wake").onclick = () => act("wake", () => cmd({ type: "wake" }, t("wake.done"), false));
  screenCtl();
  let down = null;
  const frac = (e, r) => ({ x: Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)), y: Math.min(1, Math.max(0, (e.clientY - r.top) / r.height)) });
  const outside = (e, r) => e.clientX < r.left - 4 || e.clientX > r.right + 4 || e.clientY < r.top - 4 || e.clientY > r.bottom + 4;
  img.addEventListener("pointerdown", e => { if (scr.view || !img.src || screenOff()) return; e.preventDefault(); img.setPointerCapture(e.pointerId); down = { px: e.clientX, py: e.clientY, t: performance.now(), mt: 0, r: img.getBoundingClientRect() }; });
  img.addEventListener("contextmenu", e => e.preventDefault());
  img.addEventListener("pointercancel", () => { down = null; gstClear(); });
  img.addEventListener("pointermove", e => {
    if (!down) return; const d = down;
    if (!d.mt) { if (Math.hypot(e.clientX - d.px, e.clientY - d.py) < 12) return; d.mt = performance.now(); }   // speed: first move .. last move (not the hold before or a pause before letting go)
    d.lt = performance.now();
    const a = frac({ clientX: d.px, clientY: d.py }, d.r), z = frac(e, d.r);
    outside(e, d.r) ? arrow(a, z, "cancel", t("swp.cancel")) : arrow(a, z, "drag", t("swp.release"));
  });
  img.addEventListener("pointerup", e => {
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
  screenStart();
}
