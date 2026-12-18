// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// ---- live status: PIN gate, banners, phone card, strip, check-in, SOS, listen, per-kid action buttons ----
// Legacy phone (paired, no PIN): a screen with no way around it until the PIN is saved. Setting it on the child phone
// itself is not offered (the child holds it); the on-device admin session reaches this only via the Authenticator.
function pinGate(a) {
  screenStop();
  a.className = ""; a.innerHTML = `<div class="solo">${localBar()}
  <div class="head">${kidAv(cur)}<div><div class="t1">${esc(cur.name)}</div></div></div>
  <div class="card"><h2>${ic("key-round")} ${t("pinGate.h")}</h2><p>${t("pinGate.p")}</p>
    <div class="pairf"><input id="f-gp1" type="password" inputmode="numeric" maxlength="8" autocomplete="new-password" placeholder="${esc(t("pair.pin1"))}" aria-label="${esc(t("pair.pin1"))}">
    <input id="f-gp2" type="password" inputmode="numeric" maxlength="8" autocomplete="new-password" placeholder="${esc(t("pair.pin2"))}" aria-label="${esc(t("pair.pin2"))}">
    <button class="pri" id="gpGo">${ic("key-round")} ${t("pinGate.go")}</button></div><p class="err" id="gpE" role="alert"></p></div></div>`;
  localWire();
  const go = $("#gpGo"), err = $("#gpE");
  go.onclick = async () => {
    const x = $("#f-gp1").value, y = $("#f-gp2").value;
    if (!/^\d{4,8}$/.test(x)) return err.textContent = t("pe.bad pin");
    if (x !== y) return err.textContent = t("pe.mismatch");
    if (APP && cachedAt) return err.textContent = t("pinGate.off");
    go.disabled = true; err.textContent = t("pinGate.wait"); clearTimeout(saveT);
    const k = cur, e = edit;
    try { e.pin = x; await putRules(k, e); if (k === cur) { lastSig = ""; render(); } }
    catch (er) { delete e.pin; go.disabled = false; err.textContent = er.message; toast("err|" + er.message); }
  };
}

// Header status line + banner stack (priority order, 1 shown + "N more"). SOS and check-ins sit on top and never fold.
let banAll = false;
const banHid = new Set();   // banners hidden with their x: this page session only, they come back next time
// "Điện thoại của con" card on Hôm nay: connection, battery, screen (was one long line under the kid's name)
function phoneCard(online) {
  const appOf = p => p && p.startsWith("dev.kidguard") ? "KidGuard" : ((st.apps || []).find(a => a.pkg === p) || {}).label || p;
  const cell = (tone, i, big, sub, id) => `<${id ? `button type="button" id="${id}"` : "div"} class="pc"><span class="pci t-${tone}">${ic(i)}</span><b>${big}</b><span class="mute">${sub}</span></${id ? "button" : "div"}>`;
  const bat = +st.battery, cur0 = st.screenOn && st.current ? appOf(st.current) : "", n = st.net;
  // network cell: the real link (Wi-Fi name / carrier / data), not just "online"; tap = details. Old apps send no net.
  const nIcon = !online || (n && n.type === "none") ? "wifi-off" : n && n.type === "cell" ? "signal" : n && n.type !== "wifi" ? "globe" : "wifi";
  const nBig = !n ? (online ? t("live.on") : t("live.off")) : esc(n.ssid || n.carrier || tc("dv.n.", n.type, n.type));
  return `<div class="lhead"><h2>${ic("smartphone")} ${t("pc.title")}</h2></div><div class="pcg">`
    + cell(online ? "ok" : "bad", nIcon, nBig, n ? (online ? "" : t("live.off") + " · ") + ago(lastSeen()) : ago(lastSeen()), n ? "pcNet" : "")
    + cell(st.charging ? "ok" : bat <= 15 ? "bad" : bat <= 30 ? "warn" : "info", st.charging ? "zap" : "battery-full", bat + "%", st.charging ? t("pc.charging") : t("pc.battery"), "pcBat")
    + cell(st.screenOn ? "info" : "mute", "smartphone", st.screenOn ? t("pc.on") : t("pc.off"), cur0 ? esc(cur0) : t("pc.screen"))
    + `</div>`;
}
function netSheet() {
  const n = st && st.net; if (!n) return;
  const kv = (k, v) => v === undefined || v === null || v === "" ? "" : `<div class="dvkv"><span>${k}</span><b>${v}</b></div>`;
  // Tailscale: its address whenever the phone has one (basic mode: set up by hand, state stays "off" but ip is found);
  // else say why in words (was the bare JS value "false", owner 2026-11-17)
  const T = st.ts || {}, ts = T.ip ? esc(T.ip) : `<span class="mute" style="font-weight:400">${t(T.installed ? "net.tsOff" : "net.tsNone")}</span>`;
  sheet(`<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead(n.type === "cell" ? "signal" : "wifi", t("net.h"))}
    ${kv(t("dv.net"), esc(tc("dv.n.", n.type, n.type)) + (n.metered && n.type !== "none" ? ` <span class="mute" style="font-weight:400">· ${t("dv.metered")}</span>` : ""))}
    ${n.type === "wifi" ? kv(t("net.ssid"), n.ssid ? esc(n.ssid) : `<span class="mute" style="font-weight:400">${t("net.noSsid")}</span>`) : ""}
    ${kv(t("net.carrier"), n.carrier && esc(n.carrier))}
    ${n.rssi != null ? kv(t("net.signal"), (n.bars != null ? n.bars + "/4 · " : "") + n.rssi + " dBm") : ""}
    ${kv(t("net.band"), n.ghz && n.ghz + " GHz")}${kv(t("net.speed"), n.mbps && n.mbps + " Mbps")}
    ${kv(t("net.ip"), n.ip && esc(n.ip))}${st.ts ? kv(t("net.ts"), ts) : ""}
    ${kv(t("net.mac"), n.hwMac && esc(n.hwMac))}${n.hwMac && n.type === "wifi" ? `<p class="mute">${t("net.macNote")}</p>` : ""}
    ${kv(t("net.seen"), ago(lastSeen()))}</div>`);
}
document.addEventListener("click", e => { if (e.target.closest && e.target.closest("#pcNet")) netSheet(); });
// Battery history (owner 2026-11-22): state.batLog = [[t, pct, charging 0/1]] since yesterday's midnight, one point per
// change or 30 min (BatLog.kt). Line breaks after 90 min with no point (phone off / app stopped); charging = green band.
{   // block: no new page globals (check-assets ceiling)
  const BAT_GAP = 90 * 60000;
  const batStats = function (L, now) {
    // drain: % lost per hour over unplugged stretches of the last 24 h (no gaps); last charge: the newest charging run
    let lost = 0, ms = 0, ch = null;
    for (let i = 1; i < L.length; i++) {
      const [t0, p0, c0] = L[i - 1], [t1, p1, c1] = L[i];
      if (!c0 && !c1 && t1 - t0 <= BAT_GAP && t0 >= now - 864e5) { lost += Math.max(0, p0 - p1); ms += t1 - t0; }
    }
    for (let i = L.length - 1; i >= 0; i--) if (L[i][2]) {
      let j = i; while (j > 0 && L[j - 1][2]) j--;   // across gaps too: off while on the charger is still one charge
      const end = i + 1 < L.length ? L[i + 1] : L[i];   // first unplugged point = when it came off the charger
      ch = { from: L[j][0], p0: j > 0 ? L[j - 1][1] : L[j][1], to: end[0], p1: Math.max(L[i][1], end[1]), on: i === L.length - 1 };
      break;
    }
    return { rate: ms >= 36e5 ? lost / (ms / 36e5) : null, ch };
  }
  const batChart = function (L, now, x0 = new Date(now - 864e5).setHours(0, 0, 0, 0), one = false) {
    const W = 320, H = 150, l = 30, r = 8, top = 8, b = 22;
    const X = t => l + (t - x0) / (now - x0) * (W - l - r), Y = p => top + (100 - p) / 100 * (H - top - b);
    let g = "";
    for (const p of [0, 50, 100]) g += `<line x1="${l}" x2="${W - r}" y1="${Y(p)}" y2="${Y(p)}" stroke="var(--line)"/><text x="${l - 4}" y="${Y(p) + 4}" text-anchor="end" font-size="10" fill="var(--mute)">${p}%</text>`;
    for (let d = new Date(x0); +d < now; d.setHours(d.getHours() + 6)) {
      const x = X(+d), h = d.getHours();
      if (h === 0) g += `<line x1="${x}" x2="${x}" y1="${top}" y2="${H - b}" stroke="var(--stroke2)" stroke-dasharray="3 3"/>`;
      if (x < W - r - 12 && (h === 0 || x - X(x0) > (one ? 20 : 60))) g += `<text x="${x}" y="${H - 6}" text-anchor="${+d === x0 ? "start" : "middle"}" font-size="10" fill="var(--mute)">${h === 0 ? (one ? "0h" : esc(t(+d < x0 + 864e5 ? "bat.yest" : "sel.r.today"))) : h + "h"}</text>`;
    }
    let band = "", path = "", bs = null;   // bs = start of the charging run being drawn (one rect per run)
    for (let i = 0; i < L.length; i++) {
      const [t0, p0, c0] = L[i], nx = L[i + 1] || [now, p0, c0], cut = nx[0] - t0 > BAT_GAP;
      const t1 = cut ? Math.min(now, t0 + 30 * 60000) : nx[0];   // a point counts for at most its heartbeat when nothing follows
      if (c0 && bs == null) bs = t0;
      if (bs != null && (cut || !nx[2] || i === L.length - 1)) { band += `<rect x="${X(bs).toFixed(1)}" y="${top}" width="${Math.max(1, X(t1) - X(bs)).toFixed(1)}" height="${H - top - b}" fill="var(--ok)" opacity=".16"/>`; bs = null; }
      path += `${i === 0 || L[i][0] - L[i - 1][0] > BAT_GAP ? "M" : "L"}${X(t0).toFixed(1)},${Y(p0).toFixed(1)}`;
      if (cut || i === L.length - 1) path += `L${X(t1).toFixed(1)},${Y(p0).toFixed(1)}`;
    }
    return `<svg id="batSvg" viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="${esc(t("bat.chart"))}" style="display:block;touch-action:pan-y">${g}${band}
      <path d="${path}" fill="none" stroke="var(--accent)" stroke-width="2" stroke-linejoin="round"/>
      <line id="batCur" y1="${top}" y2="${H - b}" stroke="var(--fg)" opacity="0" stroke-width="1"/><circle id="batDot" r="4" fill="var(--accent)" opacity="0"/></svg>`;
  }
  // owner 2026-12-08 "xem ngày cũ hơn, reuse button bên lịch sử vị trí": dayBtn picks a day; today = live 2-day chart from
  // state.batLog, an older day = that day 0h-24h from the phone's kghist.db (logday `bat`, LAN direct or relay POST + poll)
  const batSheet = function () {
    if (!st) return;
    const k = cur, today = dkey(Date.now()), live = Array.isArray(st.batLog) ? st.batLog : null, cache = {};
    let day = today, busy = "", err = "";
    const kv = (a, v) => `<div class="dvkv"><span>${a}</span><b>${v}</b></div>`;
    const clean = a => a.filter(q => Array.isArray(q) && q.length >= 3).sort((a, c) => a[0] - c[0]);
    const oldest = st.hist && st.hist.oldest > 0 ? dkey(st.hist.oldest) : dkey(Date.now() - 6 * 864e5);
    let L = null, now = 0, x0 = 0;
    const body = () => {
      const past = day !== today; L = past ? cache[day] : live && clean(live);
      const d0 = new Date(+day.slice(0, 4), +day.slice(5, 7) - 1, +day.slice(8, 10)).getTime();
      now = past ? new Date(d0).setDate(new Date(d0).getDate() + 1) : Math.max(Date.now(), L && L.length ? L[L.length - 1][0] : 0);
      x0 = past ? d0 : new Date(now - 864e5).setHours(0, 0, 0, 0);
      const pick = st.hist ? `<div style="margin:4px 0 8px">${dayBtn("bat", { sel: day, min: oldest < today ? oldest : today, max: today, nav: true, onPick: d => { day = d; draw(); } })}</div>` : "";
      if (past && busy === day) return pick + `<p class="mute">${t("seen.wait")}</p>`;
      if (past && err) return pick + `<p class="mute">${ic("triangle-alert")} ${esc(err)}</p>`;
      if (!L) return pick + `<p class="mute">${ic("triangle-alert")} ${t("bat.old")}</p>`;
      if (L.length < 2) return pick + `<p class="mute">${t(past ? "bat.noDay" : "bat.none")}</p>`;
      const s = batStats(L, now), c = s.ch, day0 = new Date(now).setHours(0, 0, 0, 0), at = v => (!past && v < day0 ? t("bat.yest") + " " : "") + hhmm(v);
      return `${pick}${batChart(L, now, x0, past)}<p class="mute" id="batTip" style="margin:4px 0 8px;min-height:1.4em;font-size:13px">${t("bat.tip")}</p>
        ${s.rate != null ? kv(t("bat.rate"), t(past ? "bat.rateD" : "bat.rateV", s.rate < 1 ? s.rate.toFixed(1) : Math.round(s.rate))) : ""}
        ${c ? kv(t(c.on && !past ? "bat.chNow" : "bat.chLast"), c.on && !past ? t("bat.chSince", at(c.from), c.p0) : t("bat.chV", at(c.from), at(c.to), c.p0, c.p1)) : ""}
        <p class="mute" style="font-size:12px">${ic("info")} ${t("bat.note")}</p>`;
    };
    const load = async d => {
      const alive = () => cur === k && day === d;
      if (fxRelay(k)) {
        let j = await call(k, "/logday", "POST", { day: d }); const asked = +j.asked || 0, fresh = x => x && (!asked || +x.at >= asked);
        for (let i = 0; !fresh(j.logday) && i < 25 && alive(); i++) { await new Promise(r => setTimeout(r, 3000)); j = await call(k, "/logday?day=" + d).catch(() => ({})); }
        if (!fresh(j.logday)) throw errOf("timeout", t("dv.old"));
        return j.logday.bat || [];
      }
      return (await call(k, "/logday?day=" + d)).bat || [];
    };
    let box = null;
    const wire = () => {
      dpBind(box);
      const svg = box.querySelector("#batSvg"); if (!svg || !L) return;
      const tip = box.querySelector("#batTip"), cur = box.querySelector("#batCur"), dot = box.querySelector("#batDot");
      const vb = svg.viewBox.baseVal, l = 30, r = 8;
      const show = e => {
        const bx = svg.getBoundingClientRect(), x = (e.clientX - bx.left) / bx.width * vb.width;
        const tm = x0 + (x - l) / (vb.width - l - r) * (now - x0);
        let q = null; for (const p of L) { if (p[0] <= tm) q = p; else break; }
        if (!q || tm - q[0] > BAT_GAP) { tip.textContent = t("bat.noData"); dot.setAttribute("opacity", 0); }
        else {
          const px = Math.min(vb.width - r, Math.max(l, x)), py = 8 + (100 - q[1]) / 100 * (vb.height - 30);
          dot.setAttribute("cx", px); dot.setAttribute("cy", py); dot.setAttribute("opacity", 1);
          tip.textContent = `${new Date(tm).toLocaleString(lang, { weekday: "short", hour: "numeric", minute: "2-digit" })} · ${q[1]}%${q[2] ? " · " + t("pc.charging") : ""}`;
        }
        cur.setAttribute("x1", x); cur.setAttribute("x2", x); cur.setAttribute("opacity", .3);
      };
      svg.addEventListener("pointermove", show); svg.addEventListener("pointerdown", show);
    };
    const draw = () => {
      if (!box || !box.isConnected) return;
      if (day !== today && !cache[day] && busy !== day) {
        busy = day; err = ""; const d = day;
        load(d).then(a => { cache[d] = clean(a); }).catch(e => { if (day === d) err = e.message || String(e.raw || e); })
          .finally(() => { if (busy === d) busy = ""; if (day === d) draw(); });
      }
      box.innerHTML = body(); wire();
    };
    const bat = +st.battery;
    sheet(`<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead(st.charging ? "zap" : "battery-full", t("bat.h"))}
      ${kv(t("bat.now"), bat + "% · " + t(st.charging ? "pc.charging" : "dv.notCharging"))}<div id="batBox"></div></div>`, pop => { box = pop.querySelector("#batBox"); draw(); });
  }
  document.addEventListener("click", e => { if (e.target.closest && e.target.closest("#pcBat")) batSheet(); });
}

function updateLive() {
  paintSave(); if (tab === "screen") screenCtl();
  const el = $("#live"), hs = $("#hst"); if (!el || !cur) return;
  if (!st) { if (hs) hs.innerHTML = `${dot(lastErr ? "bad" : "")}<span>${lastErr ? esc(lastErr) : t("connecting")}</span>`; el.innerHTML = ""; return; }
  if (viewDay) { if (hs) { delete hs.dataset.h; hs.innerHTML = `${ic("clock")}<span>${t("hist.snap", hhmm(st.t))} · ${+st.battery}%</span>`; } el.innerHTML = ""; return; }
  const lan = cur.via === "lan", online = onlineNow();
  const lost = lan ? (lastErr || Date.now() - st.t > 300000) : (seenAt && Date.now() - seenAt > 300000);
  const lostFrom = lan ? st.t : seenAt;
  const sk = document.querySelector(".kidn.on");   // sidebar dot is rendered once; keep it in step with the header
  if (sk) { sk.querySelector(".dot")?.remove(); sk.insertAdjacentHTML("beforeend", dot(online ? "on" : "bad")); }
  if (hs) { const h = `${dot(online ? "on" : "bad")}<span>${online ? t("live.on") : t("live.off")} · ${ago(lastSeen())}</span>`; if (hs.dataset.h !== h) { hs.dataset.h = h; hs.innerHTML = h; } }
  const pc = $("#phoneCard"); if (pc) { const h = phoneCard(online); if (pc.dataset.h !== h) { pc.dataset.h = h; pc.innerHTML = h; } }
  const B = [];   // [tone, icon, text]
  // the relay worker / server itself failed (Cloudflare error page, 5xx): say so, the phone is not to blame
  const down = /^(cf|http):/.test(srvWhy) && !lan ? srvWhy.replace(/^cf:/, "Cloudflare ").replace(/^http:/, "HTTP ") : "";
  // the kid can't come back by itself (owner 2026-11-18): released on the phone, or paired with the relay killed 2026-11-17
  const relT = lan || cur.via !== "relay" ? 0 : deadKid.rel(st, lastSeen());
  const gone = lan ? "" : deadKid(cur) ? "old:" : /^gone:/.test(srvWhy) ? srvWhy : relT ? "gone:" + relT : "";
  if (gone) B.push(["bad", "unlink", gone.startsWith("old:") ? t("live.oldRelay") : +gone.slice(5) ? t("live.released", dtFull(+gone.slice(5))) : t("live.releasedN"), undefined, undefined,
    `<button type="button" class="pill" id="goneDel">${ic("trash-2")} ${t(APP ? "delete" : "forget")}</button>`]);
  else if (down) B.push(["bad", "triangle-alert", t("live.relayDown", down)]);
  else if (APP && cachedAt) B.push(["warn", "wifi-off", t("live.cached", hhmm(cachedAt))]);
  if (!lan && lastNet) B.push(["warn", "wifi-off", t("live.selfOff")]);
  // LAN, the phone answered with an error: it is on and reachable, so not "off / no network"
  if (lan && lastErr && !lastNet && retryShow) B.push(["info", "loader", t("live.retrying")]);   // a retry is in flight: not the old error
  else if (lan && lastErr && !lastNet) B.push(["bad", "siren", t("live.phoneErr", esc(lastErr))]);
  else if (lost && !gone && !(!lan && lastNet)) B.push(["bad", "siren", t("live.lost", hhmm(lostFrom)) + (lastErr && lan ? " (" + esc(lastErr) + ")" : "")]);
  B.unshift(...rcBans());   // command receipts: what the parent just sent comes first
  B.push(...modeBans());
  { const rb = rebootLine(), lc = locLine(); if (rb) B.push(rb); if (lc) B.push(lc); }
  // an app said it won't run while accessibility / debugging / VPN is on (phone RefuseHint, state.refused): add it in one tap
  if (Array.isArray(st.refused)) st.refused.slice(0, 3).forEach(f => {
    const what = (f.kinds || []).map(k => k === "acc" ? t("bk.acc") : k === "dev" ? t("bk.dev") : "VPN").join(", ");
    B.push(["warn", "landmark", t("rf.live", esc(f.label || f.pkg), what, hhmm(f.at))
      + ` <button type="button" class="pill" data-rf="${esc(f.pkg)}">${ic("plus")} ${t("rf.add")}</button> <button type="button" class="pill" data-rfx="${esc(f.pkg)}">${ic("x")} ${t("rf.skip")}</button>`]);
  });
  // the kid opened an app urgently (phone Urgent, state.urgent, 0.9.82): keep it on the list, stop allowing it, or just seen
  { const u = st.urgent, R = st.rules || {}, k = u && u.pkg + "|" + u.at;
    if (u && u.pkg && !updateLive.urgSeen.has(k) && !(Array.isArray(R.accPause) && R.accPause.includes(u.pkg))) B.push(["warn", "zap",
      t(u.on ? "urg.liveOn" : "urg.live", esc(u.label || u.pkg), hhmm(u.at), hhmm(u.until))
      + ` <button type="button" class="pill" data-urga="${esc(u.pkg)}">${ic("plus")} ${t("urg.add")}</button>`
      + (R.urgentOpen !== false ? ` <button type="button" class="pill" id="urgOff">${ic("ban")} ${t("urg.stop")}</button>` : "")
      + ` <button type="button" class="pill" data-urgx="${esc(k)}">${ic("check")} ${t("urg.seen")}</button>`]); }
  // bank-app pauses (audit 2026-11-13): what is off, for which app, when it comes back, and "turn back on now"
  const bkApps = [...new Set([...(st.accPaused || []), ...(st.vpnPaused || []), ...(st.devPaused || [])])];
  if (bkApps.length) {
    const what = [(st.accPaused || []).length && t("bk.acc"), (st.vpnPaused || []).length && "VPN", (st.devPaused || []).length && t("bk.dev")].filter(Boolean).join(", ");
    const when = st.bankBackAt ? t("bk.backAt", hhmm(st.bankBackAt)) : t("bk.backLeave");
    B.push(["info", "landmark", t("bk.live", esc(bkApps.map(p => ((st.apps || []).find(a => a.pkg === p) || {}).label || p).join(", ")), what) + " " + when
      + (st.bankBackAt !== undefined ? ` <button type="button" class="pill" id="bankEndBtn">${ic("refresh-cw")} ${t("bk.endNow")}</button>` : "")]);
  }
  else if (st.acc === false && !Array.isArray(st.missing)) B.push(["warn", "triangle-alert", t("live.acc")]);
  // protections skipped for lack of a privilege (Degraded.kt, phones >= 0.9.68): the kid got a notice too
  if (Array.isArray(st.degraded) && st.degraded.length) {
    const dg = st.degraded.map(k => { const i = k.indexOf("."), a = i < 0 ? k : k.slice(0, i), p = i < 0 ? "" : k.slice(i + 1), l = ((st.apps || []).find(x => x.pkg === p) || {}).label || p;
      return esc(t("dg." + a) + (p ? " (" + l + ")" : "")); });
    B.push(["warn", "triangle-alert", t("dg.live", [...new Set(dg)].join("; "))]);
  }
  if (Array.isArray(st.missing) && st.missing.length) {   // phones >= 0.9.22: one band, one Fix (docs/protocol.md "missing")
    const m = st.missing, fp = st.fixPerms || {}, names = m.map(capName).join(", "), tap = (fp.tap || []).filter(x => m.includes(x));
    B.push(["bad", "triangle-alert", (m.length === 1 ? t("fp.live1", esc(names)) : t("fp.live", m.length, esc(names)))
      + (fp.busy ? ` <span class="mute">${t("fp.busy")}</span>` : tap.length && Date.now() - fp.at < 3600e3 ? ` <span class="mute">${t("fp.tap", esc(tap.map(capName).join(", ")))}</span>` : "")
      , undefined, undefined, fp.busy ? "" : `<button type="button" class="pill" id="fixPermsBtn">${ic("wrench")} ${t("fp.btn")}</button>`]);   // [5] = right-side action: inside the text it wrapped to its own line
  }
  if ((st.usageAccess === false || st.usageOff) && !Array.isArray(st.missing)) B.push(["bad", "triangle-alert", t("live.usage")]);
  if (st.dnsError) B.push(["warn", "triangle-alert", t("live.dns", esc(st.dnsError))]);
  if (st.locationOn === false) B.push(["warn", "triangle-alert", t("live.locOff")]);
  // worst first (stable): only the first band shows folded, and an info band ("basic mode") used to hide the red "N things are off" + Fix (owner 2026-11-16)
  const RANK = { bad: 0, warn: 1 }, B2 = B.filter(x => !(x[3] && banHid.has(x[3]))).map((x, i) => [x, i]).sort((a, c) => ((RANK[a[0][0]] ?? 2) - (RANK[c[0][0]] ?? 2)) || a[1] - c[1]).map(x => x[0]);
  const ban = x => `<div class="ban t-${x[0]}" role="status"><span class="bi">${ic(x[1])}</span><div class="x">${x[2]}${x[4] ? ` <button type="button" class="banlink" data-band="${x[3]}">${t("ban.why")}</button>` : ""}</div>${x[5] || ""}${x[4] ? `<button type="button" class="banx" data-banx="${x[3]}" aria-label="${esc(t("ban.hide"))}" title="${esc(t("ban.hide"))}">${ic("x")}</button>` : ""}</div>`;
  const strip = $("#strip") ? "" : stripHtml();   // home has its own spot under the grid buttons
  const btmBans = tab === "home" || tab === "where" || tab === "apps" || tab === "rules";
  const showAllBans = banAll || btmBans;
  el.innerHTML = sosHtml() + ciHtml() + strip + (showAllBans ? B2 : B2.slice(0, 1)).map(ban).join("")
    + (!btmBans && B2.length > 1 ? `<button type="button" class="more-ban" id="banMore" aria-expanded="${banAll}">${ic(banAll ? "chevron-down" : "chevron-right")} ${banAll ? t("ban.less") : t("ban.more", B2.length - 1)}</button>` : "");
  el.querySelectorAll("[data-band]").forEach(x => x.onclick = () => { const d = B.find(y => y[3] === x.dataset.band); if (d) ask(d[4], "OK", false, "", "", null, d[2]); });
  el.querySelectorAll("[data-banx]").forEach(x => x.onclick = () => { banHid.add(x.dataset.banx); updateLive(); });
  if ($("#goneDel")) $("#goneDel").onclick = forgetKid;
  if ($("#banMore")) $("#banMore").onclick = () => { banAll = !banAll; updateLive(); };
  wireSos(el);
  wireCi(el);
  wireStrip(el);
  actPaint();
}
// ring / listen "active strip": what is on right now on the kid's phone + one Stop button
function stripHtml() {
  if (!st || viewDay) return "";
  const local = earRtc || ($("#earAudio") && $("#earAudio").getAttribute("src"));   // our own player has its own bar (#ear)
  return (earOn() && !local ? `<div class="actbar" role="status">${ic("ear")}<span class="x">${t("live.mic", hhmm(st.listen && st.listen.since || Date.now()))}</span><button type="button" id="micStop" class="stopb" ${actSt.ear1 && actSt.ear1.s === "pend" ? 'disabled aria-busy="true"' : ""}>${actSt.ear1 && actSt.ear1.s === "pend" ? '<i class="spin" style="width:14px;height:14px"></i> ' + t("act.sending") : ic("square") + " " + t("act.off")}</button></div>` : "")
    + (ringOn() ? `<div class="actbar" role="status">${ic("bell")}<span class="x">${t("act.ringOn")}</span><button type="button" id="ringStop2" class="stopb" ${actSt.ring && actSt.ring.s === "pend" ? 'disabled aria-busy="true"' : ""}>${actSt.ring && actSt.ring.s === "pend" ? '<i class="spin" style="width:14px;height:14px"></i> ' + t("act.sending") : ic("square") + " " + t("act.off")}</button></div>` : "");
}
function wireStrip(root) {
  const m = root.querySelector("#micStop"), r = root.querySelector("#ringStop2");
  if (m) m.onclick = micStop; if (r) r.onclick = ringStop;
}
function paintStrip() {
  const s = $("#strip"); if (!s) return;
  const h = stripHtml(); if (s.dataset.h === h) return;
  s.dataset.h = h; s.innerHTML = h; wireStrip(s);
}

// ---- v0.9.7 check-in (child tapped "Con tới nơi rồi" / "Đón con với"): banner until "Đã xem" (per browser), 3 h max ----
updateLive.urgSeen = (() => { try { return new Set(JSON.parse(localStorage.getItem("kg.urgSeen") || "[]")); } catch { return new Set(); } })();   // "Đã xem" on the urgent band
let ciSeen = (() => { try { return new Set(JSON.parse(localStorage.getItem("kg.ciSeen") || "[]")); } catch { return new Set(); } })();
function ciLast() {
  const e = ((st && st.events) || []).filter(x => x.kind === "checkin" && Date.now() - x.t < 3 * 3600e3 && !ciSeen.has(x.id));
  return e[e.length - 1];
}
function ciHtml() {
  const e = !viewDay && ciLast(); if (!e) return "";
  const l = e.loc, pk = e.ck === "pickup";
  return `<div class="alert${pk ? " warn" : ""}" role="status"${pk ? "" : ' style="background:var(--ok-bg);color:var(--ok-fg)"'}>${ic(pk ? "hand" : "map-pin")} <b>${t(pk ? "ci.pickup" : "ci.arrived", esc(cur.name), hhmm(e.t))}</b> <span class="mute">· ${l ? t("ci.loc", Math.round(+l.acc || 0)) : t("ci.noLoc")}</span>
    <div class="row" style="margin-top:8px;font-weight:400"><button data-ci="where" ${l || st.location ? "" : "disabled"}>${ic("map-pin")} ${t("ci.where")}</button><button data-ci="seen" class="pri" data-id="${esc(e.id)}">${ic("check")} ${t("ci.seen")}</button></div></div>`;
}
function wireCi(el) {
  el.querySelectorAll("[data-ci]").forEach(b => b.onclick = () => {
    if (b.dataset.ci === "where") { tab = "where"; render(); return; }
    ciSeen.add(b.dataset.id); try { localStorage.setItem("kg.ciSeen", JSON.stringify([...ciSeen].slice(-50))); } catch {}
    updateLive();
  });
}

// ---- SOS (child pressed the button) ----
function sosHtml() {
  const list = (st && st.sos) || [];
  if (!list.length || viewDay) return "";
  const last = list[list.length - 1], l = st.location;
  // when the fix behind "See location" was taken; older than the SOS = where the child was before (owner 2026-11-18)
  const lt = l && +l.t ? `<div style="font-weight:400;margin-top:4px">${t("sos.locAt", (new Date(+l.t).toDateString() === new Date().toDateString() ? "" : new Date(+l.t).toLocaleDateString(lang, { day: "numeric", month: "numeric" }) + " ") + hhmm(+l.t))}${+l.t < last.t - 60000 ? " " + t("sos.locOld") : ""}</div>` : "";
  return `<div class="alert sos">${ic("siren")} ${t("sos.at", hhmm(last.t))}${list.length > 1 ? " " + t("sos.n", list.length) : ""}${lt}
    <div class="row" style="margin-top:8px;font-weight:400"><button data-sos="where">${ic("map-pin")} ${t("sos.where")}</button>
    <button data-sos="ear">${ic("ear")} ${t("listen")}</button>
    <button data-sos="ack" class="pri">${ic("check")} ${t("sos.ack")}</button></div></div>`;
}
function wireSos(el) {
  el.querySelectorAll("[data-sos]").forEach(b => b.onclick = async () => {
    const w = b.dataset.sos;
    if (w === "where") { tab = "where"; render(); }
    else if (w === "ear") earStart();
    // only the SOS shown here: one pressed after the last refresh stays until the parent sees it
    else if (await cmd({ type: "sosAck", ...((st.sos || []).length ? { sos: st.sos.map(s => s.id).join(",") } : {}) }, t("sos.cleared"), [t("sos.askAck"), t("sos.ack")])) { st.sos = []; updateLive(); }
  });
}

// ---- Listen around (LAN / Tailscale: HTTP stream below; relay: WebRTC audio, earStartRtc in call.js; silent background capture) ----
// listen errors from the phone: keys "ear.<code>"
function audAdpcm(d) {
  if (!d || d.length < 5) return null;
  const IDX = [-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8];
  const STEP = [7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767];
  let pred = d[0] | (d[1] << 8); if (pred & 0x8000) pred -= 0x10000;
  let idx = Math.max(0, Math.min(88, d[2]));
  const n = (d.length - 4) * 2, out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    const code = (i & 1) === 0 ? d[4 + (i >> 1)] & 0x0f : (d[4 + (i >> 1)] >> 4) & 0x0f;
    const step = STEP[idx];
    let diff = step >> 3;
    if (code & 4) diff += step;
    if (code & 2) diff += step >> 1;
    if (code & 1) diff += step >> 2;
    pred += code & 8 ? -diff : diff;
    if (pred > 32767) pred = 32767; else if (pred < -32768) pred = -32768;
    idx = Math.max(0, Math.min(88, idx + IDX[code]));
    out[i] = pred / 32768;
  }
  return out;
}
function audPlayer(opts = {}) {
  const direct = opts.direct !== false;
  let ctx = null, gain = null, dest = null, next = 0, muted = false;
  const unlock = () => {
    const AC = window.AudioContext || window.webkitAudioContext;
    if (!AC) return null;
    if (!ctx) {
      try {
        ctx = new AC();
        gain = ctx.createGain();
        gain.gain.value = muted ? 0 : 1;
        try {
          dest = ctx.createMediaStreamDestination(); gain.connect(dest);
          const sGain = ctx.createGain(); sGain.gain.value = 0; sGain.connect(dest);
          const sSrc = ctx.createConstantSource ? ctx.createConstantSource() : ctx.createOscillator();
          sSrc.connect(sGain); sSrc.start();
        } catch {}
        if (direct || !dest) gain.connect(ctx.destination);
        next = 0;
      } catch { ctx = null; return null; }
    }
    if (ctx && ctx.state === "suspended") try { ctx.resume().catch(() => {}); } catch {}
    return ctx;
  };
  const playPcm = (rate, raw) => {
    const c = unlock(), pcm = audAdpcm(raw);
    if (!c || !pcm || !pcm.length) return false;
    try {
      const ab = c.createBuffer(1, pcm.length, rate || 24000);
      if (ab.copyToChannel) ab.copyToChannel(pcm, 0);
      else ab.getChannelData(0).set(pcm);
      const src = c.createBufferSource();
      src.buffer = ab; src.connect(gain);
      const now = c.currentTime;
      if (!next || next < now || next - now > 0.25) next = now + 0.04;
      src.start(next);
      next += ab.duration;
      return true;
    } catch { return false; }
  };
  const playPacket = (buf) => {
    const d = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
    if (d.length < 2) return null;
    const hn = (d[0] << 8) | d[1];
    if (d.length <= 2 + hn) return null;
    let hd = {}; try { hd = JSON.parse(new TextDecoder().decode(d.subarray(2, 2 + hn))); } catch {}
    if (!hd.a) return null;
    playPcm(hd.a, d.subarray(2 + hn));
    return hd;
  };
  const setMute = (m) => { muted = !!m; if (gain) gain.gain.value = muted ? 0 : 1; };
  const stop = () => { next = 0; if (ctx) { try { ctx.close(); } catch {} ctx = null; gain = null; dest = null; } };
  return { unlock, playPcm, playPacket, setMute, stop, stream: () => dest ? dest.stream : null };
}
let earT = 0, earErr0 = "", earAudMode = "mic", earPl = null;
const earHasApp = () => !(st && +st.sdk > 0 && +st.sdk < 29);
function earAudPref() { try { return localStorage.getItem("kg_ear_aud") || "mic"; } catch { return "mic"; } }
function earBar() {
  let e = $("#ear");
  if (!e) {
    e = document.createElement("div"); e.id = "ear"; e.setAttribute("role", "status");
    e.innerHTML = `<div class="ear-top"><span class="ear-ic">${ic("ear")}</span><span id="earTxt" class="sp">${t("connecting")}</span><span id="earTag" class="tag" hidden></span></div><div class="ear-act"><button id="earRec" type="button" class="rec2" hidden></button><button id="earStop" class="bad">${ic("square")} ${t("stop")}</button></div><audio id="earAudio" autoplay playsinline preload="none"></audio>`;
    document.body.appendChild(e);
    $("#earStop").onclick = () => earStop();
    $("#earRec").onclick = () => lhToggle();
    lhBtn();
    const au = $("#earAudio");
    au.onplaying = () => { earT = earT || Date.now(); lhPlaying(au); const w = want.listen; if (w && w.on) { delete want.listen; liveOn.listen = true; actSt[w.id] = { s: "done", t: Date.now() }; actPaint(); } };
    // the phone ends the stream itself on 10 min, a blocked mic ("mic silenced") or a stuck one: say which
    const ended = async (fail) => { if (!au.getAttribute("src") && !earPlay.lan) return; earStop(); await refresh().catch(() => {}); const e0 = st && st.listen && st.listen.err, er = e0 && (e0 !== earErr0 || e0 === "no mic permission") ? e0 : "";   // a missing permission is never "old news"
      if (er || fail) toast("err|" + t("ear.fail", er ? tc("ear.", er, er) : t("e.lost"))); else toast("ok|" + t("ear.ended")); };
    au.onended = () => ended(false);
    au.onerror = () => ended(true);
    au._end = ended;
  }
  return e;
}
async function earStart(forcedAud) {
  if (!cur || earRtc) return;
  if (CAM.on() || vc) return toast("warn|" + t("cam.busyHere"));
  if (cur.via !== "lan" && !(vcOk(cur) && RTC.canListen())) return toast("warn|" + t("ear.lanOnly"));
  if (ringOn()) return toast("warn|" + t("act.noEar"));
  if (!(await onlineNow.gate("ear"))) return;
  // no mic: offer the same Fix as the "N things are off" banner (self-adb grant, else the phone opens the Permissions screen)
  if (st && st.listen && st.listen.mic === false) { if (await ask(t("ear.no mic permission"), t("fp.btn"), false, "", "", null, t("ear.cant"))) cmd({ type: "fixPerms" }, t("fp.sent"), false); return; }
  const hasApp = earHasApp();
  let chosen = forcedAud || (hasApp && ["mic", "app", "both"].includes(earAudPref()) ? earAudPref() : "mic");
  if (!forcedAud) {
    const pickHtml = hasApp ? chipRow([
      chipBtn('data-ea="mic"', `${ic("mic")} ${t("scr.a.mic")}`, chosen === "mic"),
      chipBtn('data-ea="app"', `${ic("music")} ${t("scr.a.app")}`, chosen === "app"),
      chipBtn('data-ea="both"', `${ic("sparkles")} ${t("scr.a.both")}`, chosen === "both"),
    ], { id: "earAudPick", scroll: true, aria: t("scr.a.h"), style: "margin-bottom:12px" }) : "";
    const p = ask(t("ear.ask"), t("ear.on"), false, "", pickHtml);
    const bar = $("#earAudPick");
    if (bar) bar.querySelectorAll("[data-ea]").forEach(x => {
      x.onclick = () => {
        chosen = x.dataset.ea;
        try { localStorage.setItem("kg_ear_aud", chosen); } catch {}
        bar.querySelectorAll("[data-ea]").forEach(b => { const on = b.dataset.ea === chosen; b.classList.toggle("on", on); b.setAttribute("aria-pressed", String(on)); });
      };
    });
    if (!(await p)) return;
  }
  earAudMode = chosen;
  if (cur.via !== "lan") return earStartRtc(chosen);   // reached through the relay: no HTTP stream, a WebRTC session instead
  earStart.k = cur;
  const e = earBar(), au = $("#earAudio");
  const tag = $("#earTag"); if (tag) { tag.textContent = t("scr.a." + chosen); tag.hidden = chosen === "mic"; }
  earT = 0; e.style.display = "flex"; $("#earTxt").textContent = t("connecting");
  earErr0 = st && st.listen ? st.listen.err || "" : "";   // only an error that shows up after this press is ours
  expect("listen", true, "ear1");
  if (chosen === "app" || chosen === "both") earPlayAdpcm(`${base(cur)}/listen?mode=${chosen}&k=${encodeURIComponent(cur.token)}&t=${Date.now()}`, au);
  else earPlay(`${base(cur)}/listen?k=${encodeURIComponent(cur.token)}&t=${Date.now()}`, au);
  clearInterval(earStart.i);
  earStart.i = setInterval(() => { if (earT) $("#earTxt").textContent = t("ear.live", fmtClock(Date.now() - earT)); }, 1000);
}
async function earPlayAdpcm(url, au) {
  if (earPl) earPl.stop();
  earPl = audPlayer({ direct: false });
  earPl.unlock();
  const ms = earPl.stream();
  if (ms && au) { au.srcObject = ms; try { au.play().catch(() => {}); } catch {} }
  const ctl = new AbortController(); earPlay.ctl = ctl; earPlay.lan = true;
  let failed = "";
  try {
    const r = await fetch(url, { cache: "no-store", signal: ctl.signal });
    if (!r.ok || !r.body) { const j = await r.json().catch(() => ({})); failed = j.error || "audio failed"; throw errOf(failed); }
    const rd = r.body.getReader();
    let buf = new Uint8Array(0);
    for (;;) {
      const { value, done } = await rd.read();
      if (done) break;
      if (!value || !value.length) continue;
      const nb = new Uint8Array(buf.length + value.length); nb.set(buf); nb.set(value, buf.length); buf = nb;
      while (buf.length >= 4) {
        const len = ((buf[0] << 24) | (buf[1] << 16) | (buf[2] << 8) | buf[3]) >>> 0;
        if (!len || len > 65536) { buf = new Uint8Array(0); break; }
        if (buf.length < 4 + len) break;
        const pkt = buf.subarray(4, 4 + len); buf = buf.subarray(4 + len);
        if (earPl.playPacket(pkt) && !earT) {
          earT = Date.now();
          if (ms && au && au.paused) try { au.play().catch(() => {}); } catch {}
          lhPlaying(au);
          const w = want.listen; if (w && w.on) { delete want.listen; liveOn.listen = true; actSt[w.id] = { s: "done", t: Date.now() }; actPaint(); }
        }
      }
    }
    if (!ctl.signal.aborted) { earStop(); toast("ok|" + t("ear.ended")); }
  } catch {
    if (!ctl.signal.aborted) {
      earStop();
      await refresh().catch(() => {});
      const e0 = failed || (st && st.listen && st.listen.err) || "";
      toast("err|" + t("ear.fail", e0 ? tc("ear.", e0, e0) : t("e.lost")));
    }
  }
}
// A plain <audio src> waits ~8 s before the first sound on this 32 kbit/s live stream (the browser buffers ~32 KB to
// probe it) and then stays 8 s behind. MediaSource: we feed the bytes ourselves, first sound ~0.4 s, and playback is kept
// at the live edge (a Wi-Fi hiccup jumps forward instead of adding delay for the rest of the session).
function earPlay(url, au) {
  const MS = window.ManagedMediaSource || window.MediaSource;
  if (!MS || !MS.isTypeSupported || !MS.isTypeSupported("audio/aac")) { au.src = url; au.play().catch(() => {}); return; }
  const ctl = new AbortController(), ms = new MS(); earPlay.ctl = ctl;
  au.disableRemotePlayback = true;   // required by ManagedMediaSource (iOS Safari)
  au.src = earPlay.url = URL.createObjectURL(ms);
  const fail = () => { if (!ctl.signal.aborted) { ctl.abort(); au._end && au._end(true); } };
  ms.addEventListener("sourceopen", async () => {
    let sb; try { sb = ms.addSourceBuffer("audio/aac"); sb.mode = "sequence"; } catch { return fail(); }
    const q = []; let started = false, done = false;
    const pump = () => {
      if (sb.updating || ms.readyState !== "open") return;
      if (q.length) { try { sb.appendBuffer(q.shift()); } catch { fail(); } }
      else if (done) { try { ms.endOfStream(); } catch {} }   // the phone ended it: play out, then "ended"
    };
    sb.addEventListener("updateend", () => {
      const b = au.buffered;
      if (b.length) {
        const end = b.end(b.length - 1);
        if (!started) { started = true; au.currentTime = Math.max(b.start(0), end - 0.3); au.play().catch(() => {}); }
        else if (end - au.currentTime > 1.2) au.currentTime = end - 0.3;
        if (b.start(0) < au.currentTime - 45) { try { sb.remove(0, au.currentTime - 30); return; } catch {} }   // memory stays small over 10 min
      }
      pump();
    });
    try {
      const r = await fetch(url, { cache: "no-store", signal: ctl.signal });
      if (!r.ok || !r.body) return fail();
      const rd = r.body.getReader();
      for (;;) { const { value, done: d } = await rd.read(); if (d) break; q.push(value); pump(); }
      done = true; pump();
    } catch { fail(); }
  }, { once: true });
}
function earStop(msg) {
  lhEnd();   // hist.js: close the session row (+ the recording made in this page)
  clearInterval(earStart.i); earT = 0;
  if (earPl) { earPl.stop(); earPl = null; }
  const me = earRtc; earRtc = null;   // relay session: close WebRTC, tell the relay (the phone then stops its mic and clears the notice)
  if (me) {
    if (me.c) me.c.close();
    if (me.tell !== false && me.st !== "prep") vcApi(me, "/call", "POST", { op: "end", id: me.id, why: me.why || "hangup" }).catch(() => {});
    const a = $("#earAudio"); if (a) { a.pause(); a.srcObject = null; }
  }
  const hadLan = earPlay.lan; earPlay.lan = false;
  if (earPlay.ctl) { earPlay.ctl.abort(); earPlay.ctl = null; }
  const au = $("#earAudio"), had = hadLan || (au && au.getAttribute("src")); if (au) { au.pause(); au.srcObject = null; au.removeAttribute("src"); au.load(); }
  if (earPlay.url) { URL.revokeObjectURL(earPlay.url); earPlay.url = ""; }
  const tag = $("#earTag"); if (tag) tag.hidden = true;
  const e = $("#ear"); if (e) e.style.display = "none";
  // closing the player is not enough when the Wi-Fi dropped: tell the phone too, so its mic (and banner) never sticks
  if (had && earStart.k) call(earStart.k, "/cmd", "POST", { type: "listenStop" }).catch(() => {});
  earStart.k = null;
  if (msg) toast("ok|" + msg);
  updateLive(); actPaint();
}

// ---- per-kid action buttons: idle / pending (spinner, disabled) / active (accent, tap = confirm stop) / done / error ----
// Active comes from the phone's own state (st.ring, st.listen), never from a local guess. Conflicts (docs/protocol.md
// "Action states"): no ring while listening, no listening while ringing (the phone refuses too).
const actSt = {};   // button id -> {s: "pend" | "done" | "err", t: ms}
// The phone's /state can lag a command by a poll or two. So: a sent ring/listen (or its stop) keeps the button pending
// until /state shows the wanted on/off (~8 s, then error); without a pending command, a change needs 2 polls in a row.
const liveOn = { ring: null, listen: null };   // shown state; null = nothing seen yet for this kid (take the first poll as is)
const want = {}, flips = {};                    // key -> {on, until, id}; key -> polls in a row that disagree
const rawOn = key => !!(st && st[key] && st[key].on);
function settle() {
  if (!st) return;
  for (const key of ["ring", "listen"]) {
    const raw = rawOn(key), w = want[key];
    if (w) {
      if (raw === w.on) { liveOn[key] = raw; flips[key] = 0; delete want[key]; actSt[w.id] = { s: "done", t: Date.now() }; }
      else if (Date.now() > w.until) { delete want[key]; liveOn[key] = raw; flips[key] = 0; actSt[w.id] = { s: "err", t: Date.now() }; toast("err|" + t("act.noConfirm")); setTimeout(actPaint, 6100); }
      continue;
    }
    if (liveOn[key] === null) { liveOn[key] = raw; continue; }
    if (raw !== liveOn[key]) { flips[key] = (flips[key] || 0) + 1; if (flips[key] >= 2) { liveOn[key] = raw; flips[key] = 0; } } else flips[key] = 0;
  }
}
// wait for /state to show `on` for `key`; polls every second meanwhile
function expect(key, on, id) {
  want[key] = { on, until: Date.now() + 8000, id }; actSt[id] = { s: "pend", t: Date.now() }; actPaint();
  const k = cur;
  const tick = async () => { if (!want[key] || k !== cur) return; await refresh().catch(() => {}); if (k !== cur) { delete want[key]; return; } updateLive(); if (want[key]) setTimeout(tick, 1000); else setTimeout(actPaint, 2600); };
  setTimeout(tick, 700);
}
function wantReset() { for (const k of Object.keys(want)) delete want[k]; for (const x of Object.keys(actSt)) delete actSt[x]; liveOn.ring = liveOn.listen = null; flips.ring = flips.listen = 0; }
const ringOn = () => !!liveOn.ring;
const earOn = () => !!liveOn.listen || !!earRtc || !!($("#earAudio") && $("#earAudio").getAttribute("src"));
const ACT = { lock: ["lock", "lockScr"], wake: ["lightbulb", "hm.g.wake"], ring: ["bell", "ring"], loc: ["map-pin", "locate"], loc2: ["map-pin", "where.locNew"], ear1: ["ear", "hm.g.ear"] };
const ACT_TO = {};   // 20 s without an answer = error ("the phone did not answer")
// q: the confirm question ([text, ok, danger]); asked first, so the 20 s answer timer starts only once the parent agreed
async function act(id, fn, q) {
  if (actSt[id] && actSt[id].s === "pend") return;
  const k = cur;
  if (q && !(await ask(...q))) return;
  if (cur !== k) return;
  actSt[id] = { s: "pend", t: Date.now() }; actPaint();
  const r = await Promise.race([fn(), new Promise(res => setTimeout(() => res(ACT_TO), 20000))]);
  if (cur !== k) return;   // kid switched meanwhile: the new kid's buttons start clean
  if (r === ACT_TO) toast("err|" + t("act.timeout"));
  if (r && r !== ACT_TO && Object.values(want).some(w => w.id === id)) return actPaint();   // waiting for /state to confirm
  actSt[id] = r === undefined || r === ACT_TO ? { s: "err", t: Date.now() } : { s: r.result === "queued" ? "sent" : "done", t: Date.now() };
  actPaint(); setTimeout(actPaint, 2600); if (actSt[id].s === "err") setTimeout(actPaint, 6100);
}
// .tile = round button (icon in <b>, label under it); other .act buttons = icon + label inline (the "Thêm" sheet)
function actPaint() {
  for (const id of Object.keys(ACT)) {
    const b = $("#" + id); if (!b || !b.classList.contains("act")) continue;
    const a = actSt[id], fresh = a && (a.s === "pend" || Date.now() - a.t < (a.s === "err" ? 6000 : 2500)), tile = b.classList.contains("tile");
    let cls = "", icn = ACT[id][0], lab = t(ACT[id][1]), why = "";
    if (fresh && a.s === "pend") { cls = "pend"; lab = t(id === "loc" || id === "loc2" ? "act.finding" : "act.sending"); }
    else if (id === "ring" && ringOn()) { cls = "on"; lab = t(tile ? "act.ringing" : "act.ringOn"); }
    else if (id === "ear1" && earOn()) { cls = "on"; lab = t(tile ? "act.listening" : "act.earOn"); }
    else if (id === "ring" && earOn()) { cls = "dis"; why = t("act.noRing"); }
    else if (id === "ear1" && ringOn()) { cls = "dis"; why = t("act.noEar"); }
    else if (fresh && a.s === "err") { cls = "err"; icn = "triangle-alert"; lab = t("act.err"); }
    else if (fresh) { cls = "done"; icn = "check"; lab = t(a.s === "sent" ? "act.sent" : "act.done"); }
    else if (id === "lock" && screenOff()) { icn = ACT.wake[0]; lab = t(ACT.wake[1]); }   // already locked: the useful action is waking it
    b.classList.remove("on", "pend", "done", "err", "dis"); if (cls) b.classList.add(cls);
    const h = tile ? `<b>${cls === "pend" ? '<i class="spin"></i>' : ic(icn)}</b><span>${lab}</span>` : `${cls === "pend" ? "" : ic(icn)} ${lab}`;
    if (b.innerHTML !== h) b.innerHTML = h;
    b.disabled = cls === "pend"; b.setAttribute("aria-busy", cls === "pend"); b.title = why;
    if (why) b.setAttribute("aria-disabled", "true"); else b.removeAttribute("aria-disabled");
  }
  // listening is reached through "Thêm": that round button turns amber while the mic is on
  const m = $("#moreAct");
  if (m) { const on = earOn(), h = on ? `<b>${ic("ear")}</b><span>${t("act.listening")}</span>` : `<b>${ic("ellipsis")}</b><span>${t("nav.more")}</span>`; m.classList.toggle("on", on); if (m.innerHTML !== h) m.innerHTML = h; }
  paintStrip();
}
async function ringStop() {
  if (!cur || !(await ask(t("ring.askStop"), t("ringStop")))) return;
  actSt.ring = { s: "pend", t: Date.now() }; actPaint();
  const r = await cmd({ type: "ringStop" }, t("ring.stopped"), false);
  if (r && r.result !== "queued") expect("ring", false, "ring"); else { actSt.ring = r ? { s: "sent", t: Date.now() } : { s: "err", t: Date.now() }; actPaint(); }
}
async function micStop() {
  if (!cur || !(await ask(t("ear.askStop"), t("micStop")))) return;
  const had = earRtc || ($("#earAudio") && $("#earAudio").getAttribute("src")); earStop();
  if (had) return expect("listen", false, "ear1");   // earStop already sent listenStop
  actSt.ear1 = { s: "pend", t: Date.now() }; actPaint();
  const r = await cmd({ type: "listenStop" }, t("turnedOff"), false);
  if (r && r.result !== "queued") expect("listen", false, "ear1"); else { actSt.ear1 = r ? { s: "sent", t: Date.now() } : { s: "err", t: Date.now() }; actPaint(); }
}
function fmtClock(ms) { const s = Math.floor(ms / 1000); return Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0"); }

