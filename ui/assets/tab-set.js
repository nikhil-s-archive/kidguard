// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// per-kid "seen" flags kept in this browser: the away-from-home tip, the manual key-expiry step
const kidFlag = (k, n, v) => { const key = "kg." + n + "." + (k.id || k.target || ""); try { if (v === undefined) return localStorage.getItem(key) === "1"; localStorage.setItem(key, "1"); } catch {} return false; };
// Remote access over Tailscale (state.ts). The auth key is only typed at home (LAN): it never goes through the relay.
// rule tsKeep: the phone brings a dropped / cleaned-up Tailscale back (Ts.keep). Off by default: Tailscale may be for work.
const tsKeepRow = () => edit ? `<label class="row" style="margin-top:8px"><input type="checkbox" id="f-tsk" ${edit.tsKeep ? "checked" : ""}><span class="sp">${ic("refresh-cw")} ${t("ts.keep")}</span></label>
    <p class="mute">${t("ts.keepTip")}</p>${st && st.ts && st.ts.installed === false ? `<p class="mute">${ic("triangle-alert")} ${t("ts.keepNone")}</p>` : ""}` : "";
// What the child phone reports about Tailscale (state.ts.installed / up / ip; older phones send neither: nothing shown) + "Check" + "open on the child".
// A basic-mode phone cannot install or sign in for the child: the button only opens the page / app, a person at the phone finishes it.
let tsChk = null;   // {k, at}: the parent pressed "Check" (kid, time)
function tsLinkHtml() {
  const ts = st && st.ts; if (!ts || ts.installed === undefined) return "";
  const up = !!ts.up, bad = ts.state === "error" && !up;
  const line = !ts.installed ? [t("ts.notInst"), "warn", "triangle-alert"] : up ? [t("ts.link.up", esc(ts.ip || "")), "ok", "check"] : [t("ts.link.down"), "warn", "hourglass"];
  const chk = tsChk && tsChk.k === cur && tsChk.at ? `<p class="mute">${t("ts.chkAt", hhmm(tsChk.at), st.t ? ago(st.t) : "?")}</p>` : "";
  return `<div class="alert ${line[1]}">${ic(line[2])} <span>${line[0]}${bad && ts.err ? " " + esc(ts.err) : ""}</span></div>${up ? "" : `<p class="mute">${t("ts.needHand")}</p>`}
    <div class="row" style="margin-top:8px">${up ? "" : `<button type="button" id="tsInst" class="pri">${ic("external-link")} ${t(ts.installed ? "ts.openApp" : "ts.openInst")}</button>`}<button type="button" id="tsChk">${ic("refresh-cw")} ${t("ts.check")}</button></div>${chk}`;
}
// last successful sync with the relay (state.relayOk, ms; 0 = none yet); > 10 min = the page can't reach the phone away from home
const relayOkHtml = () => { const ok = st && +st.relayOk; if (!ok) return `<span class="err">${ic("triangle-alert")} ${t("relay.syncNone")}</span>`; return Date.now() - ok > 600000 ? `<span class="err">${ic("triangle-alert")} ${t("relay.syncOld", ago(ok))}</span>` : `${ic("check")} ${t("relay.sync", ago(ok))}`; };
// why KidGuard has not brought Tailscale back yet (state.ts.why)
const tsWhyHtml = ts => (ts && ts.why && hasT("ts.why." + ts.why) ? `<p class="mute">${ic("hourglass")} ${t("ts.why." + ts.why)}</p>` : "") +
  // ts.doze (v0.9.24): Tailscale under battery optimisation goes quiet with the screen off; the phone fixes it itself when it has adb
  (ts && ts.doze ? alertBox("warn", "moon", t("ts.doze")) : "");
function tsCard(lan) {
  // basic mode: KidGuard can't install / sign in Tailscale (needs Device Owner), but a Tailscale set up by hand works and "keep on" (Ts.keep) too
  if (isBasic()) { const bi = (st && st.ts && st.ts.ip) || "";
    return secP("s-ts", "route", t("ts.h"), t("sd.ts"), bi ? [t("ts.on"), "ok"] : edit && edit.tsKeep ? [t("ts.keepB"), "ok"] : [t("off")],
      `${bi ? `<p>${ic("link")} <code>${esc("http://" + bi + ":8770")}</code></p>` : ""}${tsWhyHtml(st && st.ts)}${tsLinkHtml()}<p class="mute">${ic("info")} ${t("ts.basicOwn")}</p><p class="mute">${t("ts.basic")}</p>${tsKeepRow()}`); }
  const ts = (st && st.ts) || { state: "off" };
  const label = tc("ts.", ts.state, ts.state);
  const cls = { on: "ok", error: "bad", installing: "warn" }[ts.state] || "";
  const url = ts.ip ? `http://${ts.ip}:8770` : "";
  if (!lan && ts.state === "off") return secP("s-ts", "route", t("ts.h"), t("sd.ts"), edit && edit.tsKeep ? [t("ts.keepB"), "ok"] : [t("off")], `${tsLinkHtml()}<p class="mute">${t("ts.homeOnly")}</p>${tsKeepRow()}`);   // relay page: enabling needs home, the keep switch doesn't
  const exp = ts.state === "on" && ts.noExpiry === false && !kidFlag(cur, "tsExp");   // false only from phones that report it
  return secP("s-ts", "route", t("ts.h"), t("sd.ts"), [esc(label), cls], `
    <p class="mute">${t("ts.p")}</p>
    ${ts.host ? `<p>${t("ts.host", "<b>" + esc(ts.host) + "</b>")}</p>` : ""}
    ${ts.err ? alertBox("warn", "triangle-alert", esc(ts.err)) : ""}
    ${tsWhyHtml(ts)}
    ${url ? `<p>${ic("link")} <code>${esc(url)}</code>${ts.noExpiry ? ` <span class="tag ok">${t("ts.noExp")}</span>` : ""}</p>` : ""}
    ${exp ? `<div class="alert warn">${ic("triangle-alert")} <span>${t("ts.expP", "<b>" + esc(ts.host || "kid") + "</b>")}
      <span class="row" style="margin-top:8px"><a class="lnkbtn" href="https://login.tailscale.com/admin/machines" target="_blank" rel="noopener">${ic("link")} ${t("ts.machines")}</a><button type="button" id="tsExpOk">${ic("check")} ${t("ts.expDone")}</button></span></span></div>` : ""}
    ${lan ? `<p class="mute">${t("ts.keyP")}</p>
    <ol class="mute" style="margin:6px 0 10px;padding-left:20px"><li>${t("ts.s1")}</li><li>${t("ts.s2")} <a href="https://login.tailscale.com/admin/settings/keys" target="_blank" rel="noopener">${t("ts.keysPage")}</a></li><li>${t("ts.s3")}</li></ol>
    <div class="row"><input id="f-ts-key" class="sp" type="password" autocomplete="off" placeholder="tskey-api-… / tskey-auth-…" aria-label="${esc(t("ts.key"))}"></div>
    <div class="row" style="margin-top:8px"><input id="f-ts-host" class="sp" placeholder="${esc(t("ts.hostPh"))}" aria-label="${esc(t("ts.hostPh"))}" value="${esc(ts.host || "")}"><button id="tsOn" class="pri">${ic("route")} ${ts.state === "off" ? t("turnOn") : t("ts.again")}</button></div>`
      : `<p class="mute">${t("ts.homeOnly")}</p>`}
    ${ts.state === "off" ? tsKeepRow() : `<p class="mute">${ic("refresh-cw")} ${t("ts.keepOn")}</p>`}
    ${ts.state !== "off" ? `<button id="tsOff" class="bad" style="margin-top:8px">${ic("x")} ${t("ts.remove")}</button>
    <p class="mute">${t("ts.after", esc(ts.host || "kid"))}</p>` : ""}`, ts.state === "error" || exp);
}

// Self-update of the child app (state.update, v0.9): status line, "update now", rule autoUpdate.
// Countdown under the "pair another parent phone" button: from the child's state, or from our own command until a newer state arrives.
let pairLocal = null;
function pairTick() {
  const el = $("#pairOut"); if (!el || !st) { clearInterval(pairTick.i); return; }
  const end = pairLocal && st.t < pairLocal.at ? pairLocal.end : (st.pairUntil || 0), left = end - Date.now();
  el.innerHTML = left > 0 ? `${ic("hourglass")} ${t("pairT.on", "<b>" + fmtClock(left) + "</b>")}` : t("pairT.off");
}
// Developer options (state.dev, v0.9.6): banking apps refuse to open while on; "devOff" turns it off, "devOn" (0.9.7) back on.
// devPend {kid, want, at, ok, fail}: from pressing a button until a state shows `want`, an error answer, or a verdict:
// "ok" (the phone checked it) but a state taken 5 s later still says otherwise = something switched it back;
// queued on the relay: still on in a state 90 s after the press; no state at all: 3 min (a timer redraws, refresh may not).
let devPend = null;
function devCard() {
  const d = st.dev; if (!d) return "";   // child older than 0.9.6
  const on = !!(d.on || d.adb), p = devPend && devPend.kid === cur ? devPend : null;
  if (p && !p.fail && on === p.want) devPend = null;
  else if (p && !p.fail && p.ok && st.t > p.ok + 5000) p.fail = t("dev.reOn");
  else if (p && !p.fail && st.t > p.at + 90000) p.fail = t("dev.stillOn");
  else if (p && !p.fail && Date.now() - p.at > 180000) p.fail = t("dev.timeout");
  const bk = (st.devPaused || []).length ? alertBox("info", "landmark", `${t("dev.bankPaused", esc(st.devPaused.map(x => ((st.apps || []).find(a => a.pkg === x) || {}).label || x).join(", ")))}`) : "";
  const busy = p && !p.fail && on !== p.want, fail = p && p.fail ? alertBox("warn", "triangle-alert", t(p.want ? "dev.failOn" : "dev.fail", esc(p.fail))) : "";
  return secP("s-dev", "code", t("dev.h"), t("sd.dev"), [on ? t("dev.on") : t("dev.off"), on ? "warn" : "ok"], on ? `<p class="mute">${t("dev.p")}${d.adb ? " " + t("dev.adb") : ""}</p>
    ${fail}
    ${d.canOff ? `<button id="devOff" ${busy ? "disabled" : ""}>${ic(busy ? "hourglass" : "x")} ${busy ? t("dev.pend") : t("dev.btn")}</button>` : `<p class="mute">${ic("circle-help")} ${t("dev.cant")}</p>`}` : `${bk || `<p class="mute">${ic("check")} ${t("dev.offP")}</p>`}${fail}
    ${d.canOn && !bk ? `<button id="devOn" ${busy ? "disabled" : ""}>${ic(busy ? "hourglass" : "code")} ${busy ? t("dev.pendOn") : t("dev.onBtn")}</button>` : ""}`, on || !!fail);
}
async function devOff(want) {
  want = want === true;
  if (want && !(await ask(t("dev.askOn"), t("dev.onBtn")))) return;   // turning off: CONFIRM.devOff (kid.js)
  const k = cur, p = devPend = { kid: k, want, at: Date.now(), ok: 0, fail: "" }; render();
  const r = await cmd({ type: want ? "devOn" : "devOff" }, t(want ? "dev.doneOn" : "dev.done"), false);
  // cmd() already toasted the reason; "ok" / "queued" stay pending until a state settles it (see devPend)
  if (devPend === p) { if (!r) p.fail = t("upd.unknown"); else if (r.result === "ok") p.ok = Date.now(); else if (r.result !== "queued") p.fail = r.result; }
  clearTimeout(devOff.t); devOff.t = setTimeout(() => { if (devPend === p && tab === "set") render(); }, 181000);
  render(); setTimeout(refresh, r && r.result === "queued" ? 15000 : 1500);
}
// adb terminal (state.sh, owner 2026-11-11): `adbShell` runs one shell command through the phone's own paired adb
// (PIN-gated, output comes back in the next state, LAN or relay); `adbTcp` keeps `adb connect <ip>:5555` open.
let shText = "";
// After unpairing a parent device: the /go relay link is the same for every parent, so offer to make a new one
// (phone: relay{url, renew:true} answers a new id/token; an older phone answers the old ones = unchanged).
async function relayRenew(k, nm, direct) {
  if (!direct && !(await ask(t("relay.sharedAsk", nm), t("relay.renewGo")))) return;
  const old = k.relay && k.relay.token, r = await cmd({ type: "relay", url: st.relay, renew: true }, undefined, false);
  if (!r || k !== cur) return;
  if (r.token && r.token !== old && /^[0-9a-f]+$/.test(r.id || "")) { k.relay = { url: (k.relay && k.relay.url) || r.url || st.relay, id: r.id, token: r.token }; save(kids); toast("ok|" + t("relay.renewDone")); lastSig = ""; render(); }
  else toast("warn|" + t("relay.renewSame"));
}
function shCard() {
  const s = st.sh; if (!s) return "";
  const host = (() => { try { return new URL(st.lan).hostname; } catch { return ""; } })();
  if (!s.can) return secP("s-sh", "terminal", t("sh.h"), t("sd.sh"), [t("sh.off"), ""], `<p class="mute">${ic("circle-help")} ${t("sh.cant")}</p>`, false);
  const log = (s.log || []).slice().reverse().map(e => `<div class="card" style="margin:8px 0;padding:8px 10px">
    <div class="mute" style="font-size:12px">${esc(ago(e.at))} · ${e.ms || 0} ms</div>
    <div style="font-family:ui-monospace,Menlo,monospace;font-size:13px;word-break:break-all"><b>$ ${esc(e.cmd)}</b></div>
    <pre style="margin:6px 0 0;white-space:pre-wrap;word-break:break-all;font-size:12px;max-height:320px;overflow:auto">${e.err ? `<span style="color:var(--bad)">${esc(tc("sh.err.", e.err, t("sh.errX", e.err)))}</span>` : esc(e.out || t("sh.empty"))}</pre></div>`).join("");
  // not open yet: why (a bank app's pause / no adb link = needs Wi-Fi) + "open now" (resets the 10-minute retry; owner 2026-11-13)
  const wait = s.tcpWhy ? t("sh.tcpWhy." + s.tcpWhy) : t("sh.tcpWait");
  const tcp = s.tcp ? (s.tcpUp ? `<p>${ic("check")} ${t("sh.tcpUp")}<br><code>adb connect ${esc(host || "IP")}:${s.port || 5555}</code></p>`
    : `<p class="mute">${ic("hourglass")} ${wait}</p><button id="shTcpNow">${ic("refresh-cw")} ${t("sh.tcpNow")}</button>`) : "";
  return secP("s-sh", "terminal", t("sh.h"), t("sd.sh"), [s.tcp ? t(s.tcpUp ? "sh.tcpOn" : "sh.tcpPend") : t("sh.on"), s.tcp ? "warn" : ""], `<p class="mute">${t("sh.p")}</p>
    <div class="row" style="gap:6px"><input id="f-sh" class="sp" autocomplete="off" autocapitalize="off" spellcheck="false" maxlength="2000" placeholder="pm list packages -3" aria-label="${esc(t("sh.h"))}" value="${esc(shText)}" style="font-family:ui-monospace,Menlo,monospace">
    <button id="shRun" ${s.busy ? "disabled" : ""}>${ic(s.busy ? "hourglass" : "play")} ${t(s.busy ? "sh.busy" : "sh.run")}</button></div>
    ${log}${log ? `<button id="shClear">${ic("eraser")} ${t("sh.clear")}</button>` : ""}
    <hr style="margin:14px 0;border:0;border-top:1px solid var(--line)">
    <label class="row" style="gap:8px"><input type="checkbox" id="f-shTcp" ${s.tcp ? "checked" : ""}> <b>${t("sh.tcp")}</b></label>
    <p class="mute" style="font-size:13px">${t("sh.tcpP")}</p>${tcp}`, !!(s.log && s.log.length) || s.tcp);
}
async function shRun() {
  const el = $("#f-sh"), v = (el && el.value || "").trim(); if (!v) return;
  shText = v;
  const r = await cmd({ type: "adbShell", cmd: v }, t("sh.sent"), [t("sh.ask", v), t("sh.run")]);
  if (r && (r.result === "ok" || r.result === "queued")) { shText = ""; [1500, 5000, 15000, 30000].forEach(ms => setTimeout(refresh, ms)); }
}
async function shTcpNow() {
  const r = await cmd({ type: "adbTcp", on: true }, t("sh.tcpSent"));
  if (r) [2000, 8000, 20000].forEach(ms => setTimeout(refresh, ms));
}
async function shTcp(on) {
  const r = await cmd({ type: "adbTcp", on }, t(on ? "sh.tcpSent" : "sh.tcpOffSent"), on ? [t("sh.tcpAsk"), t("sh.tcpBtn"), true] : false);
  if (!r) render(); else [2000, 15000].forEach(ms => setTimeout(refresh, ms));
}
// "Chức năng & quyền": every feature with ok / the permissions it still needs (state.features, phone >= 0.9.9).
// A row opens where that feature is set up (owner 2026-11-11), through the feature search's qsGo: [tab, section, rules segment, apps sub-tab].
const FEAT_GO = { launcher: ["rules", "r-kid", "safe"], launcherLock: ["rules", "r-kid", "safe"], debloat: ["apps", "a-clean"],
  limits: ["rules", "r-day", "time"], block: ["apps", "a-apps"], usage: ["rep"], location: ["where"], screen: ["screen"],
  remote: ["set", "s-remote"], noUninstall: ["rules", "r-block", "safe"], dns: ["rules", "r-net", "safe"], lockLocation: ["rules", "r-block", "safe"] };
function featGo(id) {
  const g = FEAT_GO[id]; if (!g || !navOk(g[0])) return;
  qsGo({ tab: g[0], sec: g[1] || "", seg: g[2] || "" });
}
function featCard() {
  const F = Array.isArray(st.features) ? st.features : null; if (!F) return "";
  const n = F.filter(f => f.ok).length;
  const name = f => esc(hasT("ft_" + f.id) ? t("ft_" + f.id) : f.id);
  const rows = F.map(f => `<tr class="${f.ok ? "" : "no"}"><th scope="row">${FEAT_GO[f.id] && navOk(FEAT_GO[f.id][0]) ? `<button type="button" class="ftgo" data-ft="${esc(f.id)}">${name(f)} ${ic("chevron-right")}</button>` : name(f)}</th>
    <td>${f.ok ? tagEl("ok", "check", t("ft.ok")) : tagEl("warn", "lock", t("cap_need", esc((f.missing || []).map(capName).join(", ") || "?")))}</td></tr>`).join("");
  const ag = st.autoGrant, agL = ag && +ag.left > 0 ? alertBox("warn", "hourglass", `<span>${t("ag.left", +ag.left)}${ag.next > Date.now() ? ", " + t("ag.next", hhmm(ag.next)) : ""}${ag.err ? " · " + esc(tc("ag.err.", ag.err, ag.err)) : ""}${ag.err && st.adbWhy && hasT("ag.why." + st.adbWhy) ? `<br><span class="mute">${t("ag.why." + st.adbWhy)}</span>` : ""}${ag.at > 0 ? ` <span class="mute">· ${t("ag.at", ago(ag.at))}</span>` : ""}</span> <button type="button" class="pill" data-fixperms>${ic("refresh-cw")} ${t("ag.now")}</button>`) : "";
  // basic mode: it can be bypassed; what Device Owner adds and what upgrading costs, before anyone starts it (owner 2026-11-13)
  const tamper = st.caps && st.caps.owner === false ? `<div class="alert warn">${ic("shield")} <span>${t("tm.d")}
    <details><summary>${t("tm.see")}</summary><ul>${["tm.l1", "tm.l2", "tm.l3"].map(k => `<li>${t(k)}</li>`).join("")}</ul>
    <p>${t("tm.do")}</p><p><b>${t("tm.before")}</b></p><ul>${["tm.b1", "tm.b2", "tm.b3"].map(k => `<li>${t(k)}</li>`).join("")}</ul></details></span></div>` : "";
  return secP("s-feat", "list-checks", t("ft.h"), t("ft.d"), [`${n}/${F.length}`, n === F.length ? "ok" : "warn"], `${agL}${tamper}<div class="tblw"><table class="ft"><tbody>${rows}</tbody></table></div>
    <p class="mute">${t("ft.p")}</p>`, n < F.length || !!agL);
}
function updCard() {
  const u = st.update; if (!u) return "";   // child older than 0.9: no self-update
  const newer = (a, b) => { const x = String(a).split(".").map(Number), y = String(b).split(".").map(Number); for (let i = 0; i < Math.max(x.length, y.length); i++) { const d = (x[i] || 0) - (y[i] || 0); if (d) return d > 0; } return false; };
  const has = u.latest && newer(u.latest, st.version);
  const v = esc(u.latest);
  const line = u.status === "checking" ? t("upd.checking") : u.status === "downloading" ? `${t("upd.dl", v)}${u.pct >= 0 ? ` ${u.pct}%` : ""}` : u.status === "installing" ? t("upd.inst", v)
    : u.status === "ready" ? t("upd.ready", v)
    : u.status === "failed" ? `${ic("triangle-alert")} ${t("errX", esc(u.err || t("upd.unknown")))}` : has ? t("upd.has", v) : t("upd.latest");
  const busy = u.status === "downloading" || u.status === "installing" || u.status === "checking";
  return secP("s-upd", "refresh-cw", t("upd.h"), t("sd.upd"), has ? [t("upd.has", v), "warn"] : [esc(st.version || "?"), "ok"], `
    <p style="overflow-wrap:anywhere">${t("upd.kid", "<b>" + esc(st.version || "?") + "</b>")} · ${line}${u.checkedAt ? ` <span class="mute">· ${t("upd.checked", ago(u.checkedAt))}</span>` : ""}</p>
    <label class="row"><input type="checkbox" id="f-au" ${edit && edit.autoUpdate ? "checked" : ""}><span class="sp">${t("upd.auto")}</span></label>
    <div class="row" style="margin-top:8px"><button id="updNow" ${busy ? "disabled" : ""}>${ic("refresh-cw")} ${t("upd.now")}</button></div>${uiPackHtml()}`, has || busy || u.status === "failed");
}
// paired parent devices (state.devices, phone >= 0.9.8). Our own row: "self" on LAN; on the relay page, sha256(token)[:8].
const devIds = new Map();
async function devIdOf(k) {
  if (devIds.has(k.token)) return devIds.get(k.token);
  try { const h = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(k.token)));
    const id = [...h.slice(0, 4)].map(x => x.toString(16).padStart(2, "0")).join(""); devIds.set(k.token, id); return id; }
  catch { devIds.set(k.token, ""); return ""; }   // no WebCrypto (plain http): just no "this device" mark
}
function devsHtml() {
  const D = st.devices; if (!Array.isArray(D)) return "";
  const me = devIds.get(cur.token);
  return D.map(d => { const self = d.self || (!!me && d.id === me);
    return `<div class="app"><span class="ib">${ic(d.name === "relay" ? "globe" : "smartphone")}</span><div class="nm"><b>${d.name === "relay" ? t("dev.relay") : d.name ? esc(d.name) : t("dev.noName")}</b>
      ${d.name === "relay" ? `<span class="mute" style="display:block">${t("dev.relayD")}</span>` : ""}<span class="mute">${self ? `<span class="tag t-info" style="margin:0 4px 0 0">${t("dev.self")}</span>` : ""}${t("dev.at", d.at ? new Date(d.at).toLocaleDateString(lang) : "—")} · ${t("dev.last", d.last ? ago(d.last) : "—")}</span></div>
      <button type="button" class="bad" data-unp="${esc(d.id)}">${ic("unlink")} ${t("dev.unpair")}</button></div>`; }).join("") || `<p class="mute">${t("none")}</p>`;
}
// ---- "Cài đặt máy": volume, brightness, screen timeout, DND (command `setting`, state `sys`) ----
// The phone's state is the truth: a control shows the phone's value unless a change of ours is still on its way.
// pend[key] = {v, id, at, s: "pending" | "sent" | "fail", why}. "sent" = the phone answered ok (LAN); every change waits
// for a state carrying its result (sys.last[key].id), then the control follows the phone again. A failed one rolls back.
const SYS_TO = [15, 30, 60, 120, 300, 600].map(s => s * 1000);
const sysUi = { k: null, pend: {}, done: {}, drag: null, deb: {} };
function sysOf() { if (sysUi.k !== cur) { sysUi.k = cur; sysUi.pend = {}; sysUi.done = {}; } return st && st.sys; }
function sysPhone(s, key) {   // the phone's value for a key
  if (key.startsWith("vol.")) { const a = s.vol && s.vol[key.slice(4)]; return a ? +a[0] : null; }
  if (key === "bright") return s.bright ? +s.bright[0] : null;
  return s[key] ?? null;
}
// settle our changes against the phone's state: its result for our id, else a timeout once the phone has clearly synced since
function sysSettle(s) {
  const now = Date.now(), last = s.last || {}, lan = cur.via === "lan";
  for (const [key, p] of Object.entries(sysUi.pend)) {
    const r = last[key];
    if (r && r.id === p.id) {
      if (r.res === "ok") { delete sysUi.pend[key]; sysUi.done[key] = now; } else Object.assign(p, { s: "fail", why: r.res });
    } else if (p.s === "sent" && now - p.at > 30000) { delete sysUi.pend[key]; sysUi.done[key] = now; }   // said ok, state just lagging
    else if (p.s === "pending" && (lan ? now - p.at > 30000 : now - p.at > 90000 && lastSeen() > p.at + 45000)) Object.assign(p, { s: "fail", why: "timeout" });
  }
}
function sysCtl(s, key) {   // value shown + status html
  const p = sysUi.pend[key], v = p && p.s !== "fail" ? p.v : sysPhone(s, key);
  const stt = p ? (p.s === "fail" ? `<span class="tag bad" role="status">${ic("triangle-alert")} ${esc(t("sys.fail", tc("sr.", p.why, p.why)))}</span>`
    : `<span class="tag" role="status">${ic("hourglass")} ${t(cur.via === "lan" ? "sys.pending" : "sys.queued")}</span>`)
    : Date.now() - (sysUi.done[key] || 0) < 4000 ? `<span class="tag ok" role="status">${ic("check")} ${t("sys.done")}</span>` : "";
  return { v, stt };
}
function sysHtml() {
  const s = sysOf();
  if (!s || viewDay) return "";
  sysSettle(s);
  const can = s.can || {}, rows = [];
  const range = (key, icon, label, min, max, shown, off, why) => {
    const { v, stt } = sysCtl(s, key), id = "f-sys-" + key.replace(".", "-");
    return `<div style="margin:10px 0"><label class="row" for="${id}"><span>${ic(icon)}</span><span class="sp">${label}</span><b data-sysv="${key}">${v == null ? "—" : shown(v)}</b>${stt}</label>
      <input type="range" id="${id}" data-sys="${key}" min="${min}" max="${max}" step="1" value="${v ?? min}" style="width:100%" ${off || v == null ? "disabled" : ""} aria-label="${esc(label)}">
      ${why ? `<div class="mute">${why}</div>` : ""}</div>`;
  };
  for (const [key, icon] of [["vol.ring", "bell"], ["vol.media", "music"], ["vol.alarm", "alarm-clock"]]) {
    const a = s.vol && s.vol[key.slice(4)]; if (!a) continue;
    rows.push(range(key, icon, t("sys." + key.slice(4)), 0, +a[1], v => v + "/" + +a[1], !can.vol, !can.vol ? t("sys.volFixed") : key === "vol.ring" && s.dnd ? t("sys.ringDnd") : ""));
  }
  if (s.bright) {
    const max = +s.bright[1] || 255, auto = sysCtl(s, "autoBright"), autoOn = !!auto.v;
    rows.push(range("bright", "sun", t("sys.bright"), 1, max, v => Math.round(v * 100 / max) + "%", !can.bright || autoOn,
      !can.bright ? t("sys.noWrite") : autoOn ? t("sys.autoHint") : ""));
    if (s.autoBright != null) rows.push(`<label class="row" style="margin:10px 0"><input type="checkbox" data-sys="autoBright" ${autoOn ? "checked" : ""} ${can.bright ? "" : "disabled"}><span class="sp">${t("sys.auto")}</span>${auto.stt}</label>`);
  }
  if (s.timeoutMs != null) {
    const { v, stt } = sysCtl(s, "timeoutMs"), opts = SYS_TO.includes(+v) ? SYS_TO : SYS_TO.concat(+v).sort((a, b) => a - b);
    const lbl = ms => ms < 60000 || ms % 60000 ? t("sys.sec", Math.round(ms / 1000)) : t("fmt.m", ms / 60000);
    rows.push(`<div style="margin:10px 0"><label class="row" for="f-sys-to"><span>${ic("timer")}</span><span class="sp">${t("sys.timeout")}</span>${stt}</label>
      <select id="f-sys-to" data-sys="timeoutMs" style="width:100%" ${can.timeout ? "" : "disabled"}>${opts.map(o => `<option value="${o}" ${o === +v ? "selected" : ""}>${esc(lbl(o))}</option>`).join("")}</select>
      ${can.timeout ? "" : `<div class="mute">${t("sys.noWrite")}</div>`}</div>`);
  }
  if (s.dnd != null) {
    const { v, stt } = sysCtl(s, "dnd");
    rows.push(`<label class="row" style="margin:10px 0"><input type="checkbox" data-sys="dnd" ${v ? "checked" : ""} ${can.dnd ? "" : "disabled"}><span>${ic("bell-off")}</span><span class="sp">${t("sys.dnd")}</span>${stt}</label>
      ${can.dnd ? "" : `<div class="mute">${t("sys.noDnd")}</div>`}`);
  }
  const off = cur.via !== "lan" && Date.now() - lastSeen() > 120000;
  return `${off ? alertBox("warn", "wifi-off", t("sys.offline")) : ""}${rows.join("") || `<p class="mute">${t("sys.none")}</p>`}`;
}
// the card redraws in place on every refresh (the tab is not redrawn while a control has focus), never while a slider is held
function sysDraw() {
  const box = $("#sysCard"); if (!box) return;
  if (sysUi.drag || Object.keys(sysUi.deb).length) return;
  const h = sysHtml(); (box.closest(".cl") || box).style.display = h ? "" : "none";
  const f = document.activeElement && box.contains(document.activeElement) ? document.activeElement.id : "";
  box.innerHTML = h;
  if (f && $("#" + f)) $("#" + f).focus();
  box.querySelectorAll("[data-sys]").forEach(el => {
    const key = el.dataset.sys;
    if (el.type === "range") {
      el.onpointerdown = () => { sysUi.drag = key; };
      el.oninput = () => { const b = box.querySelector(`[data-sysv="${key}"]`), s = st.sys;   // live number while sliding, nothing sent
        if (b) b.textContent = key === "bright" ? Math.round(el.value * 100 / (+s.bright[1] || 255)) + "%" : el.value + "/" + el.max; };
    }
    // "change" = released (mouse / touch) or a key step: a short pause so held arrow keys send once
    el.onchange = () => {
      sysUi.drag = null;
      const v = el.type === "checkbox" ? el.checked : +el.value;
      clearTimeout(sysUi.deb[key]);
      sysUi.deb[key] = setTimeout(() => { delete sysUi.deb[key]; sysSend(key, v); }, el.type === "range" ? 400 : 0);
    };
  });
}
// a slider touched but not moved: no change event, so let go of it here
document.addEventListener("pointerup", () => { if (sysUi.drag) setTimeout(() => { if (sysUi.drag) { sysUi.drag = null; sysDraw(); } }, 50); });
async function sysSend(key, v) {
  const k = cur, s = st && st.sys;
  if (!s) return;
  if (v === sysPhone(s, key) && !sysUi.pend[key]) return sysDraw();
  const id = "s" + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
  sysUi.pend[key] = { v, id, at: Date.now(), s: "pending" }; delete sysUi.done[key];
  sysDraw();
  let r;
  try { r = await call(k, "/cmd", "POST", { type: "setting", key, value: v, id }); }
  catch (e) { r = { result: e.message || "failed" }; }
  const p = sysUi.pend[key];
  if (k !== cur || !p || p.id !== id) return;   // another kid open now, or a newer change took over
  if (r.result === "ok") { p.s = "sent"; refresh(); }
  else if (r.result !== "queued") Object.assign(p, { s: "fail", why: r.result || "failed" });
  sysDraw();
}

// Also on the "can't connect" card (live.js): a phone that is gone for good has no Settings tab to forget it from
async function forgetKid() {
  const fk = cur;   // typed word: forgetting a live relay kid destroys the only token (dropKid in core.js)
  if (!fk || !(await dropKid(fk, deadKid(fk) || /^gone:/.test(srvWhy) || (fk === cur && fk.via === "relay" && !!deadKid.rel(st, lastSeen()))))) return;
  boot(); navDown(0);
}
function setTab(b) {
  const lan = cur.via === "lan", S = ruleSecs(edit);
  if (Array.isArray(st.devices) && !st.devices.some(d => d.self) && !devIds.has(cur.token)) { const k = cur; devIdOf(k).then(id => { if (id && k === cur && tab === "set") { lastSig = ""; render(); } }); }
  // 17 small sections -> 12 rows (owner 2026-11-15): related ones share one sub-screen (secMix)
  const pinP = secP("s-pin", "key-round", t("pin.h"), t("pin.p"), edit.pinSet ? [t("pin.isSet"), "ok"] : [t("pin.notSet"), "warn"], `
    ${edit.pinSet ? "" : alertBox("warn", "triangle-alert", t("pin.none"))}
    <p class="mute">${edit.pinSet ? t("pin.change") : t("pin.set")}</p>
    <div class="row"><input class="sp" style="min-width:8em" id="f-pin" inputmode="numeric" type="password" placeholder="${esc(t("pin.ph"))}" aria-label="${esc(t("pin.new"))}" maxlength="8" autocomplete="new-password"><button id="savePin">${ic("key-round")} ${edit.pinSet ? t("pin.changeB") : t("pin.setB")}</button></div>
    ${edit.pinSet && "pinResetAt" in st ? (st.pinResetAt > 0
      ? alertBox("warn", "triangle-alert", `${esc(t("pin.rstPending", dtFull(st.pinResetAt)))} <button id="pinRstX" class="sp" style="margin-left:6px">${t("pin.rstCancel")}</button>`, "margin-top:10px")
      : `<p style="margin:8px 0 0"><button id="pinRst" class="sp">${ic("key-round")} ${t("pin.forgot")}</button></p>`) : ""}`, !edit.pinSet || st.pinResetAt > 0);
  const pairedP = secP("s-paired", "smartphone", t("paired.h"), t("sd.paired"), Array.isArray(st.devices) ? [String(st.devices.length)] : null, `${Array.isArray(st.devices) ? devsHtml() : `<p class="mute">${t("dev.old")}</p>`}
    <div class="row" style="margin-top:10px"><button id="openPair" class="sp">${ic("lock-open")} ${t("paired.add")}</button><button id="forget" class="sp">${ic("eraser")} ${APP ? t("forget.app") : t("forget.web")}</button></div><div id="pairOut" class="mute" style="margin-top:8px"></div>`, st.pairUntil > Date.now());
  const relayP = lan ? secP("s-relay", "globe", t("relay.h"), t("sd.relay"), st.relay ? [t("on"), "ok"] : [t("off")], `<p class="mute">${t("relay.p")}</p>
    <input id="relay" placeholder="${esc(t("relay.ph"))}" aria-label="${esc(t("relay.addr"))}" value="${esc(st.relay || DEFAULT_RELAY)}" autocapitalize="off" autocorrect="off" spellcheck="false" style="width:100%">
    <div class="row" style="margin-top:8px"><button id="saveRelay" class="pri">${ic("globe")} ${st.relay ? t("save") : t("turnOn")}</button>${st.relay ? `<button id="offRelay">${t("relay.off")}</button>` : ""}</div>
    ${st.relayBig ? `<p class="mute">${ic("info")} ${t("relay.big")}</p>` : ""}
    ${st.relayShared ? `<p class="mute">${ic("triangle-alert")} ${t("relay.shared")}</p><button id="relayRenewNow">${ic("refresh-cw")} ${t("relay.renewGo")}</button>` : ""}
    ${st.relay && st.relayOk !== undefined ? `<p class="mute">${pendHtml("relayok", relayOkHtml)}</p>` : ""}
    <p class="mute">${t("relay.self")}</p>
    <div id="relayOut">${cur.relay && st.relay ? relayParentsHtml() : ""}</div>`, !!st.relay)
    : { id: "s-conn", icn: "globe", title: t("conn.h"), chip: null, body: `<p class="mute">${t("conn.p")}</p>${st.relayBig ? `<p class="mute">${ic("info")} ${t("relay.big")}</p>` : ""}${cur.via === "relay" ? relayParentsHtml() : ""}` };
  const dangerP = secP("s-danger", "octagon-x", t("set.danger"), t("sd.danger"), null, `${isBasic() ? selfOpenHtml() : ""}<h2 style="margin-top:${isBasic() ? 18 : 0}px">${ic("unlink")} ${t("paired.unpair")}</h2><p class="mute">${t("ask.unpairAll")}</p><button id="unpair" class="bad">${ic("unlink")} ${t("paired.unpair")}</button>
    <h2 style="margin-top:18px">${ic("octagon-x")} ${t("rel.h")}</h2><p class="mute">${t("rel.p")}</p>
    <button id="release" class="bad">${ic("octagon-x")} ${t("rel.btn")}</button>`);
  const nameP = { id: "s-name", icn: "user", title: t("set.name"), chip: null, body: `<div class="row"><input id="f-name" class="sp" aria-label="${esc(t("set.name"))}" value="${esc(cur.name)}"><button id="saveName">${ic("save")} ${t("save")}</button></div>
    <label class="row" style="margin-top:12px"><input type="checkbox" id="f-ha2" ${edit.hideApp ? "checked" : ""}><span class="sp">${ic("eye-off")} ${t("anti.hideApp")}</span></label>
    <p class="mute">${ic("info")} ${t("anti.hideAppTip")}</p>` };
  const keepP = APP ? { id: "s-keep", icn: "history", title: t("keep.h"), chip: null, body: `<select id="f-days" aria-label="${esc(t("keep.h"))}">${["0", "30", "90", "365"].map(v => `<option value="${v}" ${String(kgCall("getHistoryDays") || "0") === v ? "selected" : ""}>${+v ? t("days", +v) : t("noLimitC")}</option>`).join("")}</select>
    <p class="mute">${t("keep.p")}</p>` } : null;
  const redoP = { id: "s-redo", icn: "sparkles", title: t("wz.redo"), chip: null, body: `<p class="mute">${t("wz.redoP")}</p><button type="button" id="wizRedo">${ic("refresh-cw")} ${t("wz.redoGo")}</button>` };
  const a2P = APP ? null : { id: "s-a2", icn: "smartphone", title: t("a2hs.h"), chip: null, body: `<p class="mute">${t("a2hs.p")}</p>` };
  const warnP = secP("s-warn", "triangle-alert", t("warn.h"), t("sd.warn"), [t("ok"), "ok"], `<div id="warnBox"></div>${awayTip()}`);
  const sysP = secP("s-sys", "sliders-horizontal", t("sys.h"), t("sd.sys"), null, `<div id="sysCard"></div>`);
  const phone = !isWide(), M = phone ? moreParts() : null;   // phones: the "Thêm" groups live here too (moreParts, shell.js)
  b.innerHTML = `<div id="rsx">
  ${secGrp("", [warnP])}
  ${phone ? `${M.kid}<div class="sec">${t("sec.kid")}</div><div class="list sgl">${sysP}</div>` : ""}
  ${secGrp(t("set.security"), [secMix("s-sec", "key-round", t("mx.sec"), t("mx.secD"), [pinP, S.totp], pinP.chip), pairedP])}
  ${secGrp(t("set.conn"), [secMix("s-remote", "route", t("mx.remote"), t("mx.remoteD"), [tsCard(lan), relayP]), tgHtml(), watchCard(), aiCard()], "awaySec", lan ? `<p class="mute" style="margin:0 4px 10px">${t("away.cmp")}</p>` : "")}
  ${secGrp(phone ? t("sec.setup") : t("sec.kid"), [secMix("s-kid", "user", t("mx.kid"), t("mx.kidD"), [nameP, keepP, rx.part(), redoP, a2P], null), featCard(), hd.card(), updCard(), phone ? null : sysP, secMix("s-adv", "code", t("mx.adv"), t("mx.advD"), [devCard(), shCard()], null)])}
  ${phone ? M.general : ""}
  <div class="dz" style="margin-top:22px">${secGrp("", [dangerP])}</div>
  </div>`;
  if (phone) moreWire(b);
  if ($("#awayGo")) $("#awayGo").onclick = () => subOpen("s-remote");
  if ($("#awayNo")) $("#awayNo").onclick = () => { setKidFlag(cur, "away", 1); render(); };
  rulesWire($("#rsx"), edit);
  b.querySelectorAll("[data-unp]").forEach(x => x.onclick = async () => {
    const d = (st.devices || []).find(o => o.id === x.dataset.unp); if (!d) return;
    const k = cur, self = d.self || d.id === devIds.get(k.token), nm = d.name || t("dev.noName");
    const q = [t(self ? "dev.askSelf" : "dev.ask", nm), t("dev.unpair"), true], body = { type: "unpair", id: d.id };
    if (gateOn()) { const pin = await askPin(k, q); if (pin == null) return; body.pin = pin; }
    else if (!(await ask(...q))) return;
    x.disabled = true;
    let r;
    try { r = await call(k, "/cmd", "POST", body); if (pinRefused(r)) { x.disabled = false; return; } }
    catch (e) {   // LAN answers 404 {"result":"no such device"} when it is already gone
      if (/404|no such device/.test(e.message)) { toast("warn|" + t("cr.unpair.no such device")); refresh().catch(() => {}); }
      else toast("err|" + t("errX", e.message));
      x.disabled = false; return;
    }
    if (r && r.result && r.result !== "ok" && r.result !== "queued") { toast("err|" + tc("cr.unpair.", r.result, t("cmd.answer", r.result))); x.disabled = false; return; }
    toast((r && r.result === "queued" ? "send|" : "ok|") + t(r && r.result === "queued" ? "dev.queued" : "dev.unpaired", nm));
    if (k !== cur) return;
    if (!self && d.name !== "relay" && k.via === "lan" && k.relay && st.relay) relayRenew(k, nm);   // the relay link is shared by every parent: offer a new one
    if (self) {   // this browser's token is gone: remove cleanly and go back to pairing / list
      gen++; return forgetGone(k);
    }
    st.devices = st.devices.filter(o => o !== d); lastSig = ""; render();
  });
  sysDraw();
  if ($("#f-ha2")) $("#f-ha2").onchange = e => { edit.hideApp = e.target.checked; changed(); };
  if (APP) $("#f-days").onchange = e => kgCall("setHistoryDays", e.target.value);
  rx.wire();
  $("#saveName").onclick = () => { cur.name = $("#f-name").value || t("kid"); save(kids); render(); };
  // saved right away (not the 0.5 s debounce) so the button can show sending -> saved / failed
  // forgot the PIN: the new one applies after 24 h, every parent is alerted now, the old PIN anywhere cancels it (CmdGate)
  if ($("#pinRst")) $("#pinRst").onclick = async () => {
    let n = "";
    const ok = await ask(t("pin.forgotAsk"), t("pin.forgotB"), true, "", `<input id="askPin" type="password" inputmode="numeric" autocomplete="new-password" maxlength="8" placeholder="${esc(t("pin.new"))}" aria-label="${esc(t("pin.new"))}" style="width:100%;margin-bottom:12px">`,
      () => { n = ($("#askPin") || {}).value || ""; return /^\d{4,8}$/.test(n); });
    if (ok) await cmd({ type: "pinReset", new: n }, t("pin.rstSent"), null);
  };
  if ($("#pinRstX")) $("#pinRstX").onclick = () => cmd({ type: "pinResetCancel" }, t("pin.rstCancelled"), null);
  $("#savePin").onclick = async () => {
    const f = $("#f-pin"), bt = $("#savePin"), p = f.value, k = cur, e = edit;
    if (!/^\d{4,8}$/.test(p)) { toast("warn|" + t("pin.bad")); f.focus(); return; }
    if (e.pinSet && st && "pinResetAt" in st) {   // a set PIN changes only with the old one (pinSet), never by a rules save
      const r = await cmd({ type: "pinSet", new: p }, t("pin.saved"), [t("pin.askChange"), t("pin.changeB")]);
      if (r && !String(r.result || "").startsWith("failed")) f.value = "";
      return;
    }
    clearTimeout(saveT); saveT = null; e.pin = p;
    const h0 = bt.innerHTML; bt.disabled = f.disabled = true; bt.setAttribute("aria-busy", "true"); bt.innerHTML = `<i class="spin"></i> ${t("act.sending")}`;
    try {
      await putRules(k, e); f.value = "";
      toast(k.via === "lan" ? "ok|" + t("pin.saved") : "send|" + t("sentRelay"));
      if (k === cur && tab === "set") render(); else { bt.innerHTML = h0; bt.disabled = f.disabled = false; }
    } catch (er) {
      delete e.pin; toast("err|" + t("errX", er.message)); if (k === cur) saveFail(true);
      bt.innerHTML = h0; bt.disabled = f.disabled = false; f.focus();   // the PIN stays typed: press again to retry
      if (!f.isConnected && k === cur && $("#f-pin")) { $("#f-pin").value = p; $("#f-pin").focus(); }   // a poll redrew the tab meanwhile: the new field gets it back
    } finally { bt.removeAttribute("aria-busy"); }
  };
  bindCopy(); rpWire(); hd.bind();
  if ($("#offRelay")) $("#offRelay").onclick = async () => {
    const k = cur;
    if (!(await ask(t("relay.offAsk"), t("relay.off"))) || k !== cur) return;
    const r = await cmd({ type: "relay", url: "" }, t("turnedOff"), false);
    if (r) { delete k.relay; save(kids); if (k === cur) refresh(); }
  };
  if (lan) $("#saveRelay").onclick = async () => {
    const url = $("#relay").value.trim().replace(/\/+$/, "");
    if (!/^https:\/\//.test(url)) return toast("warn|" + t("relay.https"));
    const k = cur;
    const r = await cmd({ type: "relay", url }, t("turnedOn"));
    if (r && r.token) {
      k.relay = { url: new URL(url).origin, id: r.id, token: r.token }; save(kids);
      if (k !== cur || !$("#relayOut")) return;   // kid switched while the phone answered: the credentials stay with their own kid
      $("#relayOut").innerHTML = relayParentsHtml(); rpWire();
      refresh();   // st.relay + cur.relay now set: the Watch section (and others that need the relay) redraw with their inputs
    }
  };
  if ($("#tsOn")) $("#tsOn").onclick = async () => {
    const authKey = $("#f-ts-key").value.trim();
    if (!/^[A-Za-z0-9_-]{10,300}$/.test(authKey)) return toast("warn|" + t("ts.badKey"));
    const r = await cmd({ type: "tailscale", authKey, hostname: $("#f-ts-host").value.trim() }, t("ts.installTx"));
    if (r && r.result && r.result !== "ok") toast("err|" + t("cmd.answer", r.result));
    if (r && (!r.result || r.result === "ok") && $("#f-ts-key")) $("#f-ts-key").value = "";
  };
  if ($("#tsInst")) $("#tsInst").onclick = () => cmd({ type: "tsInstall" }, t("ts.instSent"), false);
  if ($("#tsChk")) $("#tsChk").onclick = async () => { const b = $("#tsChk"), k = cur; b.disabled = true; try { await refresh1(); } catch {} if (k !== cur) return; tsChk = { k, at: Date.now() }; render(); };
  if ($("#tsExpOk")) $("#tsExpOk").onclick = () => { kidFlag(cur, "tsExp", 1); render(); };
  if ($("#tsOff")) $("#tsOff").onclick = async () => { await cmd({ type: "tailscaleOff" }, t("turnedOff")); };
  $("#openPair").onclick = async () => {
    const r = await cmd({ type: "openPairing" }, t("pairT.shown"));
    if (r && (r.result === "ok" || r.result === "queued")) { pairLocal = { at: Date.now(), end: Date.now() + 600000 }; pairTick(); }
    if (r && r.result === "set PIN first") toast("warn|" + t("pairT.pinFirst"));
  };
  clearInterval(pairTick.i); pairTick.i = setInterval(pairTick, 1000); pairTick();
  $("#unpair").onclick = async () => {
    const k = cur, r = await cmd({ type: "unpairAll" }, undefined, [t("ask.unpairAll"), t("askOk.unpairAll"), true, t("unp.word")]);
    if (r && (r.result === "ok" || r.result === "queued")) forgetGone(k);
  };
  $("#forget").onclick = forgetKid;
  if ($("#f-tsk")) $("#f-tsk").onchange = e => { if (!edit) return; edit.tsKeep = e.target.checked; changed(); };
  if ($("#devOff")) $("#devOff").onclick = () => devOff(false);
  if ($("#devOn")) $("#devOn").onclick = () => devOff(true);
  if ($("#shRun")) { $("#shRun").onclick = shRun; $("#f-sh").onkeydown = e => { if (e.key === "Enter") { e.preventDefault(); shRun(); } }; $("#f-sh").oninput = e => { shText = e.target.value; }; }
  if ($("#shClear")) $("#shClear").onclick = () => cmd({ type: "shClear" }, t("sh.cleared"), false).then(() => setTimeout(refresh, 1500));
  if ($("#f-shTcp")) $("#f-shTcp").onchange = e => shTcp(e.target.checked);
  if ($("#shTcpNow")) $("#shTcpNow").onclick = shTcpNow;
  if ($("#relayRenewNow")) $("#relayRenewNow").onclick = () => relayRenew(cur, "", true);
  if ($("#aiNew")) $("#aiNew").onclick = aiNew;
  if ($("#aiRevoke")) $("#aiRevoke").onclick = aiRevoke;
  if ($("#aiDone")) $("#aiDone").onclick = () => { aiShown = null; lastSig = ""; render(); };
  if ($("#aiCopy")) $("#aiCopy").onclick = () => { navigator.clipboard?.writeText($("#aiCfg").textContent).then(() => toast("ok|" + t("copied")), () => toast("warn|" + t("copyFail"))); };
  if ($("#wList")) { if (rpS && rpS.k === cur && Date.now() - rpS.at < 30000) wPaint(); else rpLoad(); }
  if ($("#watchGo")) { $("#watchGo").onclick = watchGo; $("#f-wcode").onkeydown = e => { if (e.key === "Enter") { e.preventDefault(); watchGo(); } }; $("#f-wcode").oninput = e => { e.target.value = e.target.value.replace(/\D/g, "").slice(0, 6); }; }
  for (const x of document.querySelectorAll(".ftgo")) x.onclick = () => featGo(x.dataset.ft);
  if ($("#f-au")) $("#f-au").onchange = e => { if (!edit) return; edit.autoUpdate = e.target.checked; changed(); };
  if ($("#updNow")) $("#updNow").onclick = () => cmd({ type: "update" }, t("upd.sent"), [t("upd.ask"), t("upd.ok")]).then(() => [2000, 6000, 15000, 30000].forEach(ms => setTimeout(refresh, ms)));
  tgWire();
  if ($("#selfOpen")) $("#selfOpen").onclick = () => cmd({ type: "selfOpen", on: true }, t("sfo.sent"), [t("sfo.ask"), t("sfo.btn"), true]).then(() => [3000, 12000].forEach(ms => setTimeout(refresh, ms)));
  if ($("#selfClose")) $("#selfClose").onclick = () => cmd({ type: "selfOpen", on: false }, t("sfo.closed"), false).then(() => setTimeout(refresh, 3000));
  $("#release").onclick = async () => {
    const k = cur, r = await cmd({ type: "release" }, t("rel.done"), [t("rel.ask"), t("rel.ok"), true, t("rel.word")]);
    if (r && (r.result === "ok" || r.result === "queued")) forgetGone(k);
  };
}

// Basic mode closes KidGuard's own app-info page (it has Uninstall / Force stop); command selfOpen (PIN) leaves it open 5 min,
// e.g. to turn a notification channel back on. Device Owner never closes that page (uninstall is blocked by policy).
function selfOpenHtml() {
  const until = st.selfOpenUntil || 0, on = until > Date.now();
  return `<h2>${ic("lock-open")} ${t("sfo.h")}</h2><p class="mute">${t("sfo.p")}</p>${on
    ? `<p>${t("sfo.until", hhmm(until))} <button id="selfClose" class="sp" style="margin-left:6px">${t("sfo.close")}</button></p>`
    : `<button id="selfOpen" class="sp">${ic("lock-open")} ${t("sfo.btn")}</button>`}`;
}

// Telegram bot run by the child phone itself (Tg.kt): the family's own @BotFather token goes to the phone (cmd tgSet),
// a chat links with the 6-digit code (or the t.me/<bot>?start=<code> link / QR, which sends "/start <code>").
// Status comes from state.tg; changes are commands (LAN and relay alike).
const TG_TRY = ["/status", "/bonus 30", "/pause 60", "/lock", "/locate", "/screen", "/block", "/msg"];
function tgHtml() {
  const g = st.tg; if (!g) return "";
  const chats = g.chats || [];
  const code = g.code && g.codeUntil > Date.now() ? g.code : "";
  const bot = g.bot ? "@" + esc(g.bot) : "bot";
  let body;
  if (!g.on) body = `
    <p>${t("tg.p")}</p>
    <p class="tgnote">${ic("info")} <span>${t("tg.one")}</span></p>
    <ol class="tgsteps">
      <li><b>${t("tg.s1h")}</b><span class="mute">${t("tg.s1")}</span>
        <a class="lnkbtn pri" href="https://t.me/BotFather" target="_blank" rel="noopener">${ic("send")} ${t("tg.openBf")}</a>${LOCAL ? `<span class="mute tgsm">${ic("info")} ${t("tg.localBf")}</span>` : ""}
        <div class="tgchat" role="img" aria-label="${esc(t("tg.chatAlt"))}">
          <span class="m me">/newbot</span>
          <span class="m">${t("tg.bf1")}</span>
          <span class="m me">${t("tg.exName")}</span>
          <span class="m">${t("tg.bf2")}</span>
          <span class="m me">${t("tg.exUser")}</span>
          <span class="m">${t("tg.bf3")}<br><span class="tok">123456789:AAH…xyz</span></span>
        </div>
        <span class="mute tgsm">${t("tg.taken")}</span></li>
      <li><b>${t("tg.s2h")}</b><span class="mute">${t("tg.s2")}</span></li>
      <li><b>${t("tg.s3h")}</b><span class="mute">${t("tg.s3")}</span>
        <span class="row"><input id="tgTok" class="sp" type="text" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="123456789:AA…" aria-label="${esc(t("tg.tok"))}"><button type="button" id="tgPaste">${ic("clipboard-paste")} ${t("tg.paste")}</button></span>
        <span id="tgTokOk" class="tgsm mute" aria-live="polite"></span>
        <button id="tgSet" class="pri">${ic("link")} ${t("tg.connect")}</button></li>
      <li><b>${t("tg.s4h")}</b><span class="mute">${t("tg.s4")}</span></li>
    </ol>
    <div class="tgfaq">
      <details><summary>${t("tg.q1")}</summary><p>${t("tg.a1")}</p></details>
      <details><summary>${t("tg.q2")}</summary><p>${t("tg.a2")}</p></details>
      <details><summary>${t("tg.q3")}</summary><p>${t("tg.a3")}</p></details>
    </div>
    <p class="mute">${ic("shield")} ${t("tg.privacy")}</p>`;
  else {
    const link = code && g.bot ? `https://t.me/${encodeURIComponent(g.bot)}?start=${code}` : "";
    const add = chats.length >= 5 ? `<p class="mute">${t("tg.max")}</p>`
      : code ? `<div class="totpqr tgqr">${link ? `<div class="qrw" role="img" aria-label="${esc(t("tg.qrAlt"))}">${qrSvg(link)}</div>` : ""}
          <p>${link ? `<a class="lnkbtn pri" href="${esc(link)}" target="_blank" rel="noopener">${ic("send")} ${t("tg.openLink")}</a><br>` : ""}
            <span class="mute">${t("tg.codeP", bot)}</span><br><b class="tgcode">${esc(code.slice(0, 3))} ${esc(code.slice(3))}</b><br>
            <span class="mute">${t("tg.until", hhmm(g.codeUntil))} · </span><button type="button" class="pill" id="tgCode">${ic("refresh-cw")} ${t("tg.again")}</button></p></div>`
      : `<button id="tgCode" class="pri">${ic("plus")} ${t("tg.newCode")}</button>`;
    body = `
    <div class="row tgbot">${ic("send")}<span class="sp"><b>${g.bot ? `<a href="https://t.me/${esc(g.bot)}" target="_blank" rel="noopener">@${esc(g.bot)}</a>` : "—"}</b>
      <span class="mute">${t("tg.runs")}</span></span>${g.err ? tagEl("bad", "triangle-alert", t("tg.errTag")) : `<span class="tag ok">${t("tg.live")}</span>`}</div>
    ${g.err ? `<p class="t-bad">${esc(tc("tg.e.", g.err, g.err))}</p>` : ""}
    <h3>${t("tg.chats")}</h3>
    ${chats.length ? `<div class="list">${chats.map(c => `<div class="li"><span class="av">${esc(String(c.name || "?").trim().charAt(0).toUpperCase())}</span><span class="x"><b>${esc(c.name || c.id)}</b><span class="sub mute">${t("tg.since", new Date(c.at).toLocaleDateString(lang))}</span></span><button type="button" class="pill" data-tgun="${esc(c.id)}">${ic("unlink")} ${t("tg.unlink")}</button></div>`).join("")}</div>`
      : `<p class="mute">${t("tg.noChats")}</p>`}
    <h3>${t(chats.length ? "tg.addMore" : "tg.addFirst")}</h3>
    ${code && chats.length < 5 ? `<p class="mute">${t("tg.linkHow")}</p>` : ""}
    ${add}
    <h3>${t("tg.tryH")}</h3>
    <p class="mute">${t("tg.tryP")}</p>
    <div class="chips tgtry">${TG_TRY.map(c => `<span class="chip">${esc(c)}</span>`).join("")}</div>
    <p style="margin-top:14px"><button id="tgOff" class="bad">${ic("octagon-x")} ${t("tg.off")}</button></p>`;
  }
  return secP("s-tg", "send", t("tg.h"), t("tg.d"), g.on ? (g.err ? [t("tg.errTag"), "bad"] : [chats.length ? t("tg.nChats", chats.length) : t("tg.noChatTag"), chats.length ? "ok" : "warn"]) : [t("off")], body, false);
}
function tgWire() {
  const again = () => setTimeout(refresh, 2500);
  const TOK = /\d{5,15}:[A-Za-z0-9_-]{30,60}/;
  const inp = $("#tgTok"), okEl = $("#tgTokOk");
  const check = () => {   // whole BotFather message pasted -> keep only the token
    const m = inp.value.match(TOK); if (m && m[0] !== inp.value) inp.value = m[0];
    okEl.className = "tgsm " + (m ? "t-ok" : inp.value.trim() ? "t-bad" : "mute");
    okEl.textContent = m ? "✓ " + t("tg.tokOk") : inp.value.trim() ? t("tg.tokBad") : "";
  };
  if (inp) { inp.oninput = check; inp.onpaste = () => setTimeout(check, 0); }
  if ($("#tgPaste")) $("#tgPaste").onclick = async () => {
    try { inp.value = await navigator.clipboard.readText(); check(); } catch (e) { inp.focus(); toast("warn|" + t("tg.pasteHand")); }
  };
  if ($("#tgSet")) $("#tgSet").onclick = async () => {
    const tok = (inp.value.match(TOK) || [""])[0];
    if (!tok) { toast("err|" + t("tg.e.bad token")); inp.focus(); return; }
    await cmd({ type: "tgSet", token: tok, lang, name: (cur && cur.name) || "" }, t("tg.setDone"), false); again();
  };
  if ($("#tgCode")) $("#tgCode").onclick = () => cmd({ type: "tgCode" }, t("tg.codeDone"), false).then(again);
  if ($("#tgOff")) $("#tgOff").onclick = () => cmd({ type: "tgOff" }, t("tg.offDone"), [t("tg.offAsk"), t("tg.off"), true]).then(again);
  document.querySelectorAll("[data-tgun]").forEach(b => b.onclick = () => cmd({ type: "tgUnlink", chat: b.dataset.tgun }, t("tg.unDone"), [t("tg.unAsk"), t("tg.unlink"), true]).then(again));
}
// Amazfit / Zepp watch (watch/ in the repo): the watch shows a 6-digit code, we send it to the relay together with
// this kid's relay login (POST /c/<id>/watch, docs/protocol.md "Watch connect"). Needs the relay: a LAN-only kid has none.
function watchCard() {
  const ok = cur.via === "relay" || !!(cur.relay && st.relay);
  return secP("s-watch", "watch", t("watch.h"), t("sd.watch"), null, ok
    ? `<p class="mute">${t("watch.p")}</p>
    <details style="margin:4px 0 8px"><summary>${ic("book-open")} ${t("wg.h")}</summary>
      <p style="margin:8px 0 4px"><b>${t("wg.which")}</b></p>
      <p style="margin:6px 0 4px">${t("wg.wear")}</p>
      <a class="btn pri" href="https://github.com/nikhil-s-archive/kidguard/releases" target="_blank" rel="noopener" style="margin:4px 0 6px">${ic("download")} ${t("wg.dl")}</a>
      <ol style="margin:4px 0 0;padding-left:18px">${["wg.w1", "wg.w2", "wg.w3"].map(k => `<li style="margin:4px 0">${t(k)}</li>`).join("")}</ol>
      <p style="margin:10px 0 4px">${t("wg.zepp")}</p>
      <p style="margin:10px 0 4px"><b>${t("wg.how")}</b></p>
      <ol style="margin:0;padding-left:18px">${["wg.s1", "wg.s2", "wg.s3"].map(k => `<li style="margin:4px 0">${t(k)}</li>`).join("")}</ol>
      <p class="mute" style="margin:8px 0 0">${t("wg.net")} <a href="${SITE}${t("wg.url")}" target="_blank" rel="noopener">${t("wg.more")}</a></p>
    </details>
    <div id="wList"><p class="mute"><i class="spin"></i></p></div>
    <p class="mute" style="margin:12px 0 6px">${t("watch.add")}</p>
    <div class="row"><input id="f-wname" maxlength="30" placeholder="${esc(t("watch.nameP"))}" aria-label="${esc(t("watch.name"))}" autocomplete="off" style="flex:1;min-width:0"></div>
    <div class="row"><input class="sp" style="min-width:8em" id="f-wcode" inputmode="numeric" pattern="[0-9]*" maxlength="6" placeholder="${esc(t("watch.ph"))}" aria-label="${esc(t("watch.code"))}" autocomplete="off"><button id="watchGo" class="pri">${ic("watch")} ${t("watch.go")}</button></div>`
    : `<p class="mute">${ic("info")} ${t("watch.needRelay")}</p>`, false);
}
async function watchGo() {
  const f = $("#f-wcode"), bt = $("#watchGo"), code = f.value.trim(), k = cur;
  if (!/^\d{6}$/.test(code)) { toast("warn|" + t("watch.bad")); f.focus(); return; }
  const wn = ($("#f-wname") && $("#f-wname").value.trim()) || t("watch.dflt"), body = { code, name: k.name, wname: wn.slice(0, 30) }, h0 = bt.innerHTML;
  bt.disabled = true; bt.setAttribute("aria-busy", "true");
  try {
    await (k.via === "relay" ? call(k, "/watch", "POST", body) : viaRelay(k, "/watch", "POST", body));
    toast("ok|" + t("watch.done", k.name)); if (k === cur && $("#f-wcode")) { f.value = ""; if ($("#f-wname")) $("#f-wname").value = ""; }
    if (rpS && rpS.k === k) rpS.at = 0;
    setTimeout(() => { if (k === cur) rpLoad(); }, 5000);   // the watch fetches its token within ~3 s: then it is in the list
  } catch (er) { toast("err|" + t("errX", er.message)); if (k === cur) f.focus(); }
  finally { if ($("#watchGo") === bt) { bt.disabled = false; bt.removeAttribute("aria-busy"); bt.innerHTML = h0; } }
}

// Connected watches = the parents of kind "watch" on the relay (own token each, docs/protocol.md "Watch connect"):
// listed here with "disconnect" (= revoke that token; the watch then forgets this kid). Shares rpS with the parents list.
function wPaint() {
  const b = $("#wList"); if (!b) return;
  const L = rpS && rpS.k === cur ? rpS : null;
  if (!L) return;
  const ws = L.list.filter(p => p.kind === "watch");
  b.innerHTML = !ws.length ? `<p class="mute">${t("watch.none")}</p>` : `<h3 style="margin:10px 0 6px">${ic("watch")} ${t("watch.list", ws.length)}</h3>` + ws.map(p => `<div class="app"><span class="ib">${ic("watch")}</span><div class="nm"><b>${esc(p.name)}</b>
      <span class="mute">${p.dev ? esc(p.dev) + " · " : ""}${t("watch.since", p.at ? ago(p.at) : "—")} · ${t("dev.last", p.seen ? ago(p.seen) : "—")}</span></div>
</div>
      <div class="row" style="margin:0 0 10px"><button type="button" data-wr="${esc(p.id)}" data-wn="${esc(p.name)}">${ic("notebook-pen")} ${t("rp.ren")}</button>
      <button type="button" class="bad" data-wx="${esc(p.id)}" data-wn="${esc(p.name)}">${ic("unlink")} ${t("watch.off")}</button></div>`).join("");
  b.querySelectorAll("[data-wr]").forEach(x => x.onclick = async () => {
    let n = "";
    const inp = `<input id="askWn" maxlength="30" value="${esc(x.dataset.wn)}" aria-label="${esc(t("watch.name"))}" style="width:100%;margin-bottom:12px">`;
    if (!(await ask(t("watch.renP"), t("rp.ren"), false, "", inp, () => !!(n = ($("#askWn") || {}).value?.trim() || "")))) return;
    const k = cur;
    if (!n || n === x.dataset.wn || k !== cur) return;
    try { const j = await rcall(k, "/parents", "POST", { rename: x.dataset.wr, name: n }); if (j && j.parents) rpS = { k, at: Date.now(), list: j.parents, pinKnown: j.pinKnown }; if (k !== cur) return; rpPaint(); toast("ok|" + t("watch.renDone")); }
    catch (e) { toast("err|" + t("errX", e.message)); }
  });
  b.querySelectorAll("[data-wx]").forEach(x => x.onclick = async () => {
    const k = cur;
    if (!(await ask(t("watch.offAsk", x.dataset.wn), t("watch.off"), true)) || k !== cur) return;
    try { const j = await rcall(k, "/parents", "POST", { revoke: x.dataset.wx }); if (j && j.parents) rpS = { k, at: Date.now(), list: j.parents, pinKnown: j.pinKnown }; if (k !== cur) return; rpPaint(); wPaint(); toast("ok|" + t("watch.offDone")); }
    catch (e) { toast("err|" + t("errX", e.message)); }
  });
}

// AI assistant (mcp/README.md): a second, limited token. The page makes it (24 random bytes = 48 hex, like a paired token) and
// sends only its sha256 (`aiToken {op:"set", hash}`, PIN-gated); the phone and the relay enforce what it may do (AiScope).
let aiShown = null;   // {k, token}: shown until "Done"; never stored
const sha256hex = async s => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)))].map(x => x.toString(16).padStart(2, "0")).join("");
function aiCfg(k, token) {
  const env = k.via === "relay" ? { KG_RELAY: APP ? k.target : relayOf(k), KG_ID: k.id } : k.relay && k.relay.url ? { KG_RELAY: k.relay.url, KG_ID: k.relay.id } : { KG_URL: k.target || location.origin };
  // a whole prompt, not bare JSON: pasted into an AI chat it must say what it is and how to install it (owner 2026-11-16:
  // the bare config with a /path/to placeholder left the AI asking "what do you want done with it?")
  env.KG_AI_TOKEN = token;
  const file = "~/kidguard-mcp.mjs", url = "https://raw.githubusercontent.com/nikhil-s-archive/kidguard/main/mcp/kidguard-mcp.mjs";
  const cli = "claude mcp add kidguard " + Object.entries(env).map(([n, v]) => `-e ${n}=${v}`).join(" ") + " -- node " + file;
  const json = JSON.stringify({ mcpServers: { kidguard: { command: "node", args: ["<ABSOLUTE PATH>/kidguard-mcp.mjs"], env } } }, null, 2);
  return t("ai.prompt", k.name, url, file, cli, json);
}
function aiCard() {
  const on = !!st.ai, show = aiShown && aiShown.k === cur ? aiShown : null;
  if (!("ai" in st)) return secP("s-ai", "bot", t("ai.h"), t("sd.ai"), null, `<p class="mute">${ic("info")} ${t("ai.old")}</p>`, false);
  return secP("s-ai", "bot", t("ai.h"), t("sd.ai"), on ? [t("on"), "ok"] : [t("off")], `
    <p class="mute">${t("ai.p")}</p>
    ${show ? `${alertBox("warn", "triangle-alert", t("ai.once"))}<p class="mute">${ic("info")} ${t("ai.where")}</p><pre id="aiCfg" style="white-space:pre-wrap;overflow-wrap:anywhere;user-select:all">${esc(aiCfg(cur, show.token))}</pre>
      <div class="row"><button id="aiCopy">${ic("clipboard-copy")} ${t("relay.copy")}</button><button id="aiDone" class="pri">${ic("check")} ${t("ai.done")}</button></div>`
    : `<div class="row"><button id="aiNew" class="pri">${ic("bot")} ${on ? t("ai.renew") : t("ai.new")}</button>${on ? `<button id="aiRevoke" class="bad">${ic("trash-2")} ${t("ai.revoke")}</button>` : ""}</div>`}`, !!show);
}
async function aiNew() {
  const k = cur;
  if (!(window.crypto && crypto.subtle)) { toast("warn|" + t("ai.nocrypto")); return; }
  const token = [...crypto.getRandomValues(new Uint8Array(24))].map(x => x.toString(16).padStart(2, "0")).join("");
  const r = await cmd({ type: "aiToken", op: "set", hash: await sha256hex(token) }, t("ai.made"), false);
  if (!r || (r.result && !["ok", "queued"].includes(r.result))) return;
  if (k === cur) { aiShown = { k, token }; lastSig = ""; render(); }
}
async function aiRevoke() { await cmd({ type: "aiToken", op: "revoke" }, t("ai.gone"), [t("ai.askRevoke"), t("ai.revoke"), true]); }

// ---- Parents on the relay (docs/protocol.md "Parents"): each parent has an own token; the shared link is phone-only.
// Adding a parent = a one-use 10-minute invite (QR + link); the list shows who has access and can remove one.
let invS = null, rpS = null;   // invS {k, link, exp}; rpS {k, at, list, pinKnown}
const rcall = (k, path, method, body) => k.via === "relay" ? call(k, path, method, body) : viaRelay(k, path, method, body);
const rpOrigin = k => k.via === "relay" ? (APP ? k.target : relayOf(k)) : k.relay.url;
const rpCred = k => k.via === "relay" ? k : k.relay;
function relayParentsHtml() { return `<div id="rpBox">${rpInner()}</div>`; }
function rpInner() {
  const iv = invS && invS.k === cur && invS.exp > Date.now() ? invS : null, L = rpS && rpS.k === cur ? rpS : null;
  const kindIc = { app: "smartphone", web: "globe", watch: "watch" };
  const rows = L ? L.list.map(p => `<div class="app"><span class="ib">${ic(kindIc[p.kind] || "globe")}</span><div class="nm"><b>${esc(p.name)}</b>
      <span class="mute">${p.me ? `<span class="tag t-info" style="margin:0 4px 0 0">${t("dev.self")}</span>` : ""}${t("rp.k." + p.kind)} · ${t("dev.last", p.seen ? ago(p.seen) : "—")}</span></div>
      ${p.me ? "" : `<button type="button" class="bad" data-rpx="${esc(p.id)}" data-rpn="${esc(p.name)}">${ic("trash-2")} ${t("rp.rm")}</button>`}</div>`).join("") : `<p class="mute"><i class="spin"></i></p>`;
  const me = L && L.list.find(p => p.me);
  return `<h3 style="margin:14px 0 6px">${ic("users")} ${t("rp.h")}</h3>${rows}
    ${L && L.pinKnown === false ? `<p class="mute">${ic("info")} ${t("rp.noPin")}</p>` : ""}
    ${me ? `<div class="row" style="margin-top:8px"><input id="rpName" maxlength="30" value="${esc(me.name)}" aria-label="${esc(t("jn.name"))}" style="flex:1;min-width:0"><button id="rpRen">${t("rp.ren")}</button></div>` : ""}
    <p class="mute" style="margin:12px 0 6px">${t("rp.invP")}</p>
    ${iv ? `<code id="goLink">${esc(iv.link)}</code><div class="totpqr"><div class="qrw" role="img" aria-label="${esc(t("scan.qrAlt"))}">${qrSvg(iv.link)}</div><p>${ic("scan-line")} ${t("rp.scan")} <b id="rpLeft"></b></p></div>
      <div class="row" style="margin-top:8px"><button id="copy">${ic("clipboard-copy")} ${t("relay.copy")}</button></div>` : ""}
    <button id="rpInv" class="pri">${ic("user-plus")} ${t("rp.inv")}</button>`;
}
function rpPaint() { wPaint(); const b = $("#rpBox"); if (!b) return; b.innerHTML = rpInner(); rpBind(); }
async function rpLoad() {
  const k = cur;
  try { const j = await rcall(k, "/parents", "GET"); if (j && Array.isArray(j.parents)) { rpS = { k, at: Date.now(), list: j.parents, pinKnown: j.pinKnown }; if (k === cur) rpPaint(); } }
  catch { if (k === cur && !(rpS && rpS.k === k)) { if ($("#rpBox")) $("#rpBox").innerHTML = `<p class="mute">${t("rp.none")}</p>`; if ($("#wList")) $("#wList").innerHTML = `<p class="mute">${t("rp.none")}</p>`; } }   // older relay: no list
}
function rpWire() { if (!$("#rpBox")) return; rpBind(); if (!(rpS && rpS.k === cur && Date.now() - rpS.at < 30000)) rpLoad(); }
function rpBind() {
  bindCopy();
  const lf = $("#rpLeft");
  if (lf) { const tick = () => { const e = $("#rpLeft"); if (!e || !invS) return; const s = Math.max(0, Math.round((invS.exp - Date.now()) / 1000)); if (!s) return rpPaint(); e.textContent = Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0"); setTimeout(tick, 1000); }; tick(); }
  if ($("#rpInv")) $("#rpInv").onclick = async () => {
    const k = cur, b = $("#rpInv"); b.disabled = true;
    try {
      const j = await rcall(k, "/invite", "POST", {});
      if (!j || !/^[0-9a-f]{32}$/.test(j.inv || "")) throw new Error("x");
      const o = relayOf({ target: rpOrigin(k) }), id = rpCred(k).id;
      invS = { k, exp: +j.exp || Date.now() + 600000, link: `${SITE}/#ri=${encodeURIComponent(o)}&rc=${encodeURIComponent(id)}&inv=${j.inv}&n=${encodeURIComponent(k.name || "")}` };
      if (k === cur) rpPaint();
    } catch (e) { toast("err|" + (e && e.message && e.message !== "x" ? e.message : t("rp.invFail"))); b.disabled = false; }
  };
  if ($("#rpRen")) $("#rpRen").onclick = async () => {
    const name = $("#rpName").value.trim(), k = cur; if (!name) return;
    try { const j = await rcall(k, "/parents", "POST", { name }); try { localStorage.setItem("kg.pname", name); } catch {} if (j && j.parents) rpS = { k, at: Date.now(), list: j.parents, pinKnown: j.pinKnown }; if (k !== cur) return; rpPaint(); toast("ok|" + t("rp.renDone")); } catch (e) { toast("err|" + e.message); }
  };
  document.querySelectorAll("[data-rpx]").forEach(x => x.onclick = async () => {
    const k = cur;
    if (!(await ask(t("rp.rmAsk", x.dataset.rpn), t("rp.rm"), true)) || k !== cur) return;
    try { const j = await rcall(k, "/parents", "POST", { revoke: x.dataset.rpx }); if (j && j.parents) rpS = { k, at: Date.now(), list: j.parents, pinKnown: j.pinKnown }; if (k !== cur) return; rpPaint(); toast("ok|" + t("rp.rmDone")); } catch (e) { toast("err|" + e.message); }
  });
}
function bindCopy() {
  const c = $("#copy"), l = $("#goLink"); if (!c || !l) return;
  c.onclick = () => { navigator.clipboard?.writeText(l.textContent).then(() => toast("ok|" + t("copied")), () => toast("warn|" + t("copyFail"))); };
}

// ---- Rules as a file / from another kid (owner 2026-11-23). Rules are a full replace on the phone, so the result is the
// whole object: the source's rules + this kid's own live / per-phone keys (KEEP). No PIN, no token in the file.
const rx = (() => {
  const KEEP = ["rev", "pin", "pinSet", "pinHash", "pinSalt", "name", "mode", "watch", "frpIds", "tsKeep", "pausedUntil", "bonus", "oneMore",
    "safeDnsPauseUntil", "vpnPause", "accPause", "devPause", "tcpPause", "passUntil", "lostOn", "lostMsg", "lostPhone", "lostLock", "lostRing"];
  const clean = r => { const o = structuredClone(r); for (const x of KEEP) delete o[x]; return o; };
  const others = () => kids.filter(k => k !== cur && !(k.id === cur.id && k.via === cur.via));
  function part() {
    const o = others();
    return { id: "s-rx", icn: "clipboard-copy", title: t("rx.h"), chip: null, body: `<p class="mute">${t("rx.p")}</p>
      <div class="row" style="flex-wrap:wrap;gap:8px"><button type="button" id="rxSave">${ic("save")} ${t("rx.save")}</button><button type="button" id="rxLoad">${ic("upload")} ${t("rx.load")}</button></div>
      ${o.length ? `<div class="row" style="margin-top:10px;gap:8px"><select id="rxFrom" class="sp" aria-label="${esc(t("rx.from"))}">${o.map((k, i) => `<option value="${i}">${esc(k.name || t("kid"))}</option>`).join("")}</select><button type="button" id="rxCopy">${ic("clipboard-copy")} ${t("rx.copy")}</button></div>` : ""}
      <input type="file" id="rxFile" accept=".json,application/json" hidden>` };
  }
  async function apply(src, from) {
    const k = cur, e = edit; if (!k || !e || viewDay) return;
    if (!(await ask(t("rx.ask", esc(k.name || t("kid")), esc(from)), t("rx.apply"))) || k !== cur || e !== edit) return;
    const nw = norm({ ...clean(src), ...Object.fromEntries(KEEP.filter(x => x in e).map(x => [x, e[x]])) });
    for (const x of Object.keys(e)) delete e[x];
    Object.assign(e, nw);
    lastSig = ""; render();
    try { await putRules(k, e); toast("ok|" + t("rx.done")); } catch (er) { toast("err|" + errSentence(er)); }
  }
  function wire() {
    if (!$("#rxSave")) return;
    $("#rxSave").onclick = () => {
      if (!edit) return;
      const text = JSON.stringify({ kidguard: "rules", v: 1, at: Date.now(), from: cur.name || "", rules: clean(edit) }, null, 1);
      const name = "kidguard-rules-" + String(cur.name || "kid").replace(/[^\p{L}\p{N}_-]+/gu, "-") + ".json";
      if (APP && window.KGApp && KGApp.dlBegin) {
        const id = KGApp.dlBegin(name, "application/json"), b = new TextEncoder().encode(text);
        let s = ""; for (const x of b) s += String.fromCharCode(x);
        if (!id || !KGApp.dlChunk(id, btoa(s))) { if (id) KGApp.dlEnd(id, "false"); return toast("err|" + t("bk.fail")); }
        KGApp.dlEnd(id, "true");
      } else fxSave(new Blob([text], { type: "application/json" }), name);
      toast("ok|" + t("bk.saved", name));
    };
    $("#rxLoad").onclick = () => $("#rxFile").click();
    $("#rxFile").onchange = async ev => {
      const f = ev.target.files && ev.target.files[0]; ev.target.value = ""; if (!f) return;
      let o; try { o = JSON.parse(await f.text()); } catch {}
      if (!o || o.kidguard !== "rules" || !o.rules || typeof o.rules !== "object" || Array.isArray(o.rules)) return toast("err|" + t("rx.bad"));
      apply(o.rules, o.from || f.name);
    };
    if ($("#rxCopy")) $("#rxCopy").onclick = async () => {
      const src = others()[+$("#rxFrom").value]; if (!src) return;
      const b = $("#rxCopy"); b.disabled = true;
      try { const s = await call(src, "/state", "GET"); if (!s || !s.rules) throw new Error("x"); b.disabled = false; apply(s.rules, src.name || t("kid")); }
      catch { b.disabled = false; toast("err|" + t("rx.fail", src.name || t("kid"))); }
    };
  }
  return { part, wire };
})();
