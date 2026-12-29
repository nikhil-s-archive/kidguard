// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// One page for both: served by the child phone on the LAN (/api/...) and by the relay worker (/c/<id>/...).
if (typeof structuredClone !== "function") window.structuredClone = o => JSON.parse(JSON.stringify(o));   // Chrome < 98 (audit 2026-11-20); the state is plain JSON
const $ = (s, el = document) => el.querySelector(s);
const esc = s => String(s ?? "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
// `lang`, `L`, `LANGS`, `loadLang` come from lang.js (loaded first: only the active language's dictionary is fetched)
const hasT = k => k in L[lang];
// t("key", a, b): chosen language -> the key itself (vi and en have the same keys: scripts/check-assets.mjs). {0} {1} = args; a {one, other} value picks a plural form by the first arg.
function t(k, ...a) {
  let v = L[lang][k] ?? k;
  if (v && typeof v === "object" && !Array.isArray(v)) { let p = "other"; try { p = new Intl.PluralRules(lang).select(+a[0]); } catch {} v = v[p] ?? v.other; }
  return typeof v === "string" ? v.replace(/\{(\d)\}/g, (m, i) => a[i] ?? "") : v;
}
const tc = (pre, code, dflt) => hasT(pre + code) ? t(pre + code) : dflt;   // a code from the phone -> its text, unknown codes as given (or dflt)
const langSel = (id = "lang") => `<select id="${id}" class="lang" aria-label="${esc(t("lang"))}">${LANGS.map(([v, n]) => `<option value="${v}" ${v === lang ? "selected" : ""}>${n}</option>`).join("")}</select>`;
function applyLang() {
  document.documentElement.lang = lang;
  document.querySelectorAll("[data-t]").forEach(e => e.textContent = t(e.dataset.t));
  document.querySelectorAll("[data-ta]").forEach(e => e.setAttribute("aria-label", t(e.dataset.ta)));
}
let reScreen = null;   // redraws the current non-kid screen after a language switch
// tell the parent app, so its native notifications use the same language
const appLang = () => { try { window.KGApp && KGApp.setLang && KGApp.setLang(lang); } catch {} };
async function setLang(l) {
  if (!LANGS.some(x => x[0] === l) || l === lang) return;
  await loadLang(l);   // first switch fetches the other dictionary
  if (!L[l]) { const s = $("select.lang"); if (s) s.value = lang; return; }   // did not load (offline): stay as is
  lang = l; try { localStorage.setItem("kg.lang", l); } catch {}
  appLang(); applyLang();
  if (cur) { lastSig = ""; render(); } else if (ov) { ovShell(); ovDraw(); } else if (reScreen) reScreen();
}
document.addEventListener("change", e => { if (e.target && e.target.classList && e.target.classList.contains("lang")) setLang(e.target.value); });
const KEY = "kg.kids";
// App mode: running inside the KidGuard parent Android app (WebView + local proxy, bridge window.KGApp).
const APP = !!window.KGApp;
// on-device parent page (child app AdminActivity): the session rides an HttpOnly cookie, JS never sees a token
const LOCAL = !APP && !!window.KGLocal;
// one slim line (it used to fill half a phone screen); "Exit" ends the session, the full rule is in its title
const localBar = () => LOCAL ? `<div class="lbar" title="${esc(t("local.why"))}">${ic("smartphone")}<span>${t("local.bar")}</span><button id="localEnd">${ic("x")} ${t("local.end")}</button></div>` : "";
function localWire() { const b = $("#localEnd"); if (b) b.onclick = () => { try { KGLocal.end(); } catch {} }; }
function localOver() { gen++; clearInterval(timer); cur = null; $("#app").className = "solo"; $("#app").innerHTML = `<div class="card mute">${ic("lock")} ${t("local.over")}</div>`; try { KGLocal.end(); } catch {} }
async function localBoot() {
  let hello = null;
  try { const r = await fetch("/api/hello"); if (r.ok) hello = await r.json(); } catch {}
  if (!hello || !hello.id) return localOver();
  let lv = 0; try { lv = window.KGLocal.lvOffered() ? 1 : 0; } catch {}
  open({ id: hello.id, token: "", name: t("kid"), via: "lan", lv });   // not in `kids`: never saved (the phone keeps `lv`)
}
const b64u = s => btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const kgCall = (m, ...a) => { try { return window.KGApp[m](...a); } catch { return null; } };
const load = () => {
  try {
    // the app's WebView origin changes with the proxy port, so prefer the app's own copy when the bridge offers one
    const fromApp = APP && typeof window.KGApp.getKids === "function" ? kgCall("getKids") : null;
    return JSON.parse(fromApp || localStorage.getItem(KEY) || "[]");
  } catch { return []; }
};
const save = (k, noSync) => {
  // healAt / fb / relayTry: per page load only (core.js relocate / learnAddrs)
  try { localStorage.setItem(KEY, JSON.stringify(k, (key, v) => key === "healAt" || key === "fb" || key === "relayTry" || key === "gateOff" || key === "migTry" || key === "icm" || key === "ikP" ? undefined : v)); } catch {}
  if (APP) kgCall("setKids", JSON.stringify(k.filter(x => x.target).map(x => ({ name: x.name, target: x.target, via: x.via, id: x.id, token: x.token, own: x.own, lv: x.lv, relay: x.relay, lan: x.lan, alt: x.alt, savedAt: x.savedAt }))));
  if (!noSync && !LOCAL) auth.syncPut(k);
};
let kids = load(), cur = null, st = null, pendingRules = null, timer = null, edit = null, tab = "home", lastErr = "", viewDay = null, histDays = null, cachedAt = 0, srvWhy = "", seenAt = 0, answered = new Set(), histSel = -1, lastNet = false;
const onLan = () => !location.pathname.startsWith("/c/") && !isRelayOrigin;
let isRelayOrigin = false;
// v0.7 basic mode: no Device Owner (old phones without mode = owner as before)
const isBasic = () => !!(st && st.mode && st.mode !== "owner");
const needOwner = (what = t("no.this")) => `<p class="mute keep">${ic("lock")} ${t("needOwner", what)}</p>`;
// Feature gating (state.features / state.caps from phones >= 0.9.8; an older phone has neither = everything counts as available).
const feat = id => { const f = st && Array.isArray(st.features) && st.features.find(x => x.id === id); return f ? { ok: !!f.ok, missing: f.missing || [] } : { ok: true, missing: [] }; };
// usable on this phone? Phones with state.features say so (owner OR a capability alternative, e.g. WRITE_SECURE_SETTINGS); older ones: not in basic mode
const canFeat = id => st && Array.isArray(st.features) ? feat(id).ok : !isBasic();
const CAPS = ["owner", "admin", "acc", "usage", "location", "notify", "battery", "home", "adb", "paired", "wss"];
// KidGuard's own adb needs wireless debugging (Android 11+): on an older phone say that, not "turn on USB debugging"
const capName = c => c === "adb" && st && +st.sdk > 0 && +st.sdk < 30 ? t("cap_adbOld") : hasT("cap_" + c) ? t("cap_" + c) : c;
// section id -> feature id (sec() dims the body of a section whose feature is not ok), tab id -> feature id (render())
const FEAT_SEC = { "r-daily": "limits", "r-grp": "limits", "r-bed": "limits", "r-wind": "limits", "r-sch": "limits", "r-dns": "dns", "r-anti": "noUninstall",
  "r-kind": "launcherLock", "r-zone": "location", "r-trk": "location", "a-clean": "debloat" };
const FEAT_TAB = { apps: "block", screen: "screen", where: "location", rep: "usage" };
// "Cần: Device Owner, Trợ năng" + how to get it; empty when the feature is available
function gateNote(id) {
  const f = feat(id); if (f.ok) return "";
  return `<div class="needline" role="note"><span class="tag warn">${ic("lock")} ${t("cap_need", esc(f.missing.map(capName).join(", ") || "?"))}</span>
    <span class="mute">${f.missing.map(c => hasT("cap_how_" + c) ? t("cap_how_" + c) : "").filter(Boolean).map(esc).join(" ")}</span></div>`;
}

const ic = n => `<svg class="si" aria-hidden="true"><use href="#i-${n}"/></svg>`;
const dot = c => `<i class="dot ${c}"></i>`;
const noEmoji = s => String(s ?? "").replace(/[\p{Extended_Pictographic}\uFE0F\u200D]/gu, "").replace(/^\s+/, "");
const TI = { ok: ["circle-check", "var(--ok)"], err: ["circle-x", "var(--bad)"], warn: ["triangle-alert", "var(--warn)"], send: ["send", ""] };
function toast(m) { const el = $("#toast"); const k = /^(ok|err|warn|send)\|/.exec(m); el.innerHTML = k ? `<span style="color:${TI[k[1]][1]}">${ic(TI[k[1]][0])}</span> ${esc(m.slice(k[0].length))}` : esc(m); el.style.display = "block"; clearTimeout(toast.t); toast.t = setTimeout(() => el.style.display = "none", 2500); }
function fmt(ms) { if (ms < 0) return "—"; const m = Math.round(ms / 60000); return m < 60 ? t("fmt.m", m) : m % 60 ? t("fmt.hm", Math.floor(m / 60), m % 60) : t("fmt.h", Math.floor(m / 60)); }
function ago(at) {
  const s = Math.max(0, Math.round((Date.now() - at) / 1000)), [v, u] = s < 60 ? [s, "second"] : s < 3600 ? [Math.round(s / 60), "minute"] : [Math.round(s / 3600), "hour"];
  try { return new Intl.RelativeTimeFormat(lang, { numeric: "always" }).format(-v, u); } catch { return v + " " + u; }
}
// block reasons (decide() codes, docs/protocol.md)
const reason = c => tc("rs.", c, t("rs.locked"));
const hhmm = at => new Date(at).toLocaleTimeString(lang, { hour: "numeric", minute: "2-digit" });
// event time: "16:19" today, "Hôm qua 16:19", "7 thg 11 16:19" (clock time everywhere, never "n giờ trước")
const evAt = at => { const k = dkey(at); return (k === dkey(Date.now()) ? "" : (k === dkey(Date.now() - 864e5) ? t("yesterday") : dm(k)) + " ") + hhmm(at); };
const dm = k => new Date(+k.slice(0, 4), +k.slice(5, 7) - 1, +k.slice(8, 10)).toLocaleDateString(lang, { day: "numeric", month: "short" });   // "YYYY-MM-DD" -> "7 thg 11" / "Nov 7"
// ---- UI kit: markup helpers shared by every tab. Never hand-write these shapes; list in docs/flows/parent-page.md "Components" ----
const dtFull = at => new Date(at).toLocaleString();   // date + time in the page language
// empty state: icon tile + text (html). The text may carry a button / <br>.
const emptyBox = (icn, html) => `<div class="empty"><span class="e">${ic(icn)}</span>${html}</div>`;
// banner: kind "warn" | "bad" | "ok" | "info" | "" ; icn (Lucide name or ""); html = message (already escaped); style = extra inline style
const alertBox = (kind, icn, html, style) => `<div class="alert${kind ? " " + kind : ""}"${style ? ` style="${style}"` : ""}>${icn ? ic(icn) + " " : ""}${html}</div>`;
// small status pill: kind "ok" | "warn" | "bad" | "t-info" | ""; icn optional; html already escaped
const tagEl = (kind, icn, html, style) => `<span class="tag${kind ? " " + kind : ""}"${style ? ` style="${style}"` : ""}>${icn ? ic(icn) + " " : ""}${html}</span>`;
// toggle chip: attrs = its data-* attributes (string), label html, on = pressed. Wrap several in chipRow().
const chipBtn = (attrs, label, on) => `<button type="button" ${attrs} class="${on ? "on" : ""}" aria-pressed="${!!on}">${label}</button>`;
// chip row: btns = array of chipBtn; o = { scroll: one line that scrolls sideways, cls: extra class, id, style, aria: group label (plain text) }
const chipRow = (btns, o = {}) => `<div class="chips${o.scroll ? " scroll" : ""}${o.cls ? " " + o.cls : ""}"${o.id ? ` id="${o.id}"` : ""}${o.style ? ` style="${o.style}"` : ""}${o.aria ? ` role="group" aria-label="${esc(o.aria)}"` : ""}>${btns.join("")}</div>`;
// tappable list row (.li): leading icon tile, title (html), optional sub line (html), chevron. attrs = id / data-* of the button. Put rows inside <div class="list">.
const navRow = (attrs, icn, title, sub) => `<button type="button" class="li" ${attrs}><span class="ib">${ic(icn)}</span><span class="x"><b>${title}</b>${sub ? `<span class="sub">${sub}</span>` : ""}</span>${ic("chevron-right")}</button>`;
const DNS = () => [["", t("off")], ["family-filter-dns.cleanbrowsing.org", "CleanBrowsing Family", 1], ["family.adguard-dns.com", "AdGuard Family", 1], ["family.cloudflare-dns.com", "Cloudflare Family", 0]];
// [host, name, forces SafeSearch + YouTube restricted via DNS]. Cloudflare Family only blocks adult/malware domains.
const WD_STEPS = [0, 15, 30, 45, 60];
// rules from older phones may lack v0.2 fields
function norm(e) {
  e.hidden = Array.isArray(e.hidden) ? e.hidden : [];   // v0.8 preinstalled apps hidden by the parent
  e.dailyByDay = Array.isArray(e.dailyByDay) && e.dailyByDay.length === 7 ? e.dailyByDay : [];
  e.dailySaved = e.dailySaved && typeof e.dailySaved === "object" ? { min: +e.dailySaved.min || 0, byDay: Array.isArray(e.dailySaved.byDay) && e.dailySaved.byDay.length === 7 ? e.dailySaved.byDay : [] } : null;   // daily limit paused (0.9.54)
  if (e.dailyMin || e.dailyByDay.length) e.dailySaved = null;   // a limit set meanwhile (template, mode) wins over the paused one
  e.schedules = e.schedules || []; e.ttLock = e.ttLock && Array.isArray(e.ttLock.cells) ? e.ttLock : { cells: [], sig: "" }; e.approved = e.approved || []; e.safeDns = e.safeDns || ""; e.safeDnsPauseUntil = +e.safeDnsPauseUntil || 0; e.noVpn = !!e.noVpn; e.noIncognito = !!e.noIncognito; e.webBlock = Array.isArray(e.webBlock) ? e.webBlock : []; e.webAllow = Array.isArray(e.webAllow) ? e.webAllow : []; e.frpIds = Array.isArray(e.frpIds) ? e.frpIds.map(String) : [];
  e.trackMin = e.trackMin === undefined ? 5 : +e.trackMin; e.lockLocation = e.lockLocation !== false; e.noAirplane = e.noAirplane !== false; e.showWatching = e.showWatching === true; e.autoUpdate = e.autoUpdate !== false; e.tsKeep = !!e.tsKeep; e.blockNew = !!e.blockNew; e.monitor = !!e.monitor; e.hideApp = e.hideApp !== false;
  e.kidClean = !!e.kidClean;
  { const w = e.watch || {}, n = w.notif || {};   // 0.9.29 what the parent may read (docs/protocol.md "Monitoring")
    e.watch = { notif: { on: !!n.on, kw: !!n.kw, apps: ["only", "except"].includes(n.apps) ? n.apps : "all", list: Array.isArray(n.list) ? n.list.map(String).slice(0, 200) : [] },
      words: (Array.isArray(w.words) ? w.words : []).map(x => String(x).trim().slice(0, 40)).filter(Boolean).slice(0, 30), cam: !!w.cam, sms: !!w.sms }; }
  e.calls = { block: ["unknown", "hidden"].includes(e.calls && e.calls.block) ? e.calls.block : "off", allow: Array.isArray(e.calls && e.calls.allow) ? e.calls.allow.map(String) : [] };   // call screening (Calls.kt)
  e.passUntil = +e.passUntil || 0;   // 0.9.16 timed pass (docs/protocol.md "More time")
  e.bedByDay = Array.isArray(e.bedByDay) && e.bedByDay.length === 7 ? e.bedByDay.map(x => String(x || "")) : []; e.oneMore = e.oneMore !== false;
  e.lostOn = !!e.lostOn; e.lostMsg = String(e.lostMsg || "").slice(0, 200); e.lostPhone = String(e.lostPhone || "").slice(0, 20); e.lostLock = e.lostLock !== false; e.lostRing = e.lostRing !== false;
  e.msgs = (Array.isArray(e.msgs) ? e.msgs : []).map(x => String(x || "").trim().slice(0, 120)).filter(Boolean).slice(0, 12);
  // 0.9.22 timed mode {name, until (ms), rules}: kept as it is (full replace), dropped when malformed or over
  const md = e.mode;
  if (md && typeof md === "object" && +md.until > Date.now() && md.name) e.mode = { name: String(md.name).slice(0, 24), until: +md.until, rules: md.rules && typeof md.rules === "object" ? md.rules : {}, ...(+md.from > 0 ? { from: +md.from } : {}) }; else delete e.mode;
  e.blocked = e.blocked || []; e.allow = e.allow || []; e.appMin = e.appMin || {};
  e.chores = Array.isArray(e.chores) ? e.chores : []; e.zones = Array.isArray(e.zones) ? e.zones : [];
  e.groups = Array.isArray(e.groups) ? e.groups : []; e.unlockMin = [15, 30, 60, 120].includes(+e.unlockMin) ? +e.unlockMin : 30;
  const wd = e.windDown || {}, li = e.lockInfo || {};   // v0.9.7
  e.windDown = { gray: !!wd.gray, min: WD_STEPS.includes(+wd.min) ? +wd.min : 30, nudge: !!wd.nudge };
  e.lockInfo = { msg: String(li.msg || ""), contact: String(li.contact || "") }; e.blockNote = String(e.blockNote || "");
  const la = e.launcher || {};   // v0.9.9 kid launcher
  e.launcher = { on: !!la.on, settings: !!la.settings, notes: la.notes !== false, lockCustom: !!la.lockCustom, shade: !!la.shade, style: ["", "be", "teen", "gon"].includes(la.style) ? la.style : "" };
  return e;
}
// index 0 = Monday, from "YYYY-MM-DD"
function dayIdx(day) { const [y, m, d] = String(day).split("-").map(Number); return (new Date(y, m - 1, d).getDay() + 6) % 7; }
function baseLimit(r, day) { return r.dailyByDay && r.dailyByDay.length === 7 && day ? +r.dailyByDay[dayIdx(day)] || 0 : r.dailyMin || 0; }
function todayLimit(r, day) { const b = baseLimit(r, day); return b ? b + (r.bonus && r.bonus.day === day ? r.bonus.min || 0 : 0) : 0; }

// Browser on the LAN: another phone's kid is reached directly at its own origin (CORS on its /api, docs/protocol.md);
// the kid of the phone that served this page keeps relative URLs.
const direct = k => !APP && k.via === "lan" && k.target && k.target !== location.origin ? k.target : "";
const lanApi = target => (APP ? "/k/" + b64u(target) : target === location.origin ? "" : target) + "/api";
// an unreachable phone on the LAN would hang a fetch for the whole TCP timeout
const quick = ms => { if (typeof AbortSignal.timeout === "function") return AbortSignal.timeout(ms); if (typeof AbortController !== "function") return undefined; const c = new AbortController(); setTimeout(() => c.abort(), ms); return c.signal; };   // Chrome < 103: no AbortSignal.timeout
function base(k) { return (APP ? "/k/" + b64u(k.target) : k.via === "lan" ? direct(k) : relayOf(k)) + (k.via === "lan" ? "/api" : "/c/" + encodeURIComponent(k.id)); }
// the kids the home list shows: app = every kid with an address; LAN browser = every LAN kid saved on this origin
const homeKids = () => APP ? kids.filter(k => k.target) : kids.filter(k => k.via === "lan");
// Error with a readable message (keys "e.<code>"); .raw keeps the original code for logic ("not live", "not paired"), .net = our own network failed
function errOf(raw, msg, retryAt) {
  let m = msg || tc("e.", raw, "");
  if (!m) { const h = /^HTTP (\d+)$/.exec(raw); m = h ? t("e.http", h[1]) : raw; }
  // relay 429 with a reset time (daily caps): say when it works again
  if (retryAt > Date.now()) { const d = new Date(retryAt); m += " " + t("e.retryAt", retryAt - Date.now() > 12 * 3600e3 ? d.toLocaleString([], { dateStyle: "short", timeStyle: "short" }) : d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })); }
  const e = new Error(m); e.raw = raw; e.net = raw === "net"; return e;
}
// X-KG-Name: how this browser shows up in the kid's "paired parent devices" list (state.devices[].name). ASCII only:
// fetch() refuses header values outside ISO-8859-1.
const KG_NAME = (() => { const u = navigator.userAgent || "";
  const br = APP ? "KidGuard app" : /Edg\//.test(u) ? "Edge" : /OPR\/|Opera/.test(u) ? "Opera" : /SamsungBrowser/.test(u) ? "Samsung Internet" : /Firefox\//.test(u) ? "Firefox" : /Chrome\//.test(u) ? "Chrome" : /Safari\//.test(u) ? "Safari" : "Browser";
  const os = /Android/.test(u) ? "Android" : /iPhone|iPad|iPod/.test(u) ? "iOS" : /Mac OS X|Macintosh/.test(u) ? "Mac" : /Windows/.test(u) ? "Windows" : /CrOS/.test(u) ? "ChromeOS" : /Linux/.test(u) ? "Linux" : "";
  return (br + (os ? " / " + os : "")).replace(/[^\x20-\x7e]/g, "").slice(0, 40); })();
async function call1(k, path, method, body, again) {
  // app mode: a cached snapshot means the phone/relay is unreachable, so commands cannot be delivered
  if (APP && method !== "GET" && viewDay && k === cur) throw new Error(t("e.viewOnly"));
  if (APP && method !== "GET" && cachedAt && k === cur) throw new Error(t("e.cachedOff"));
  // fallen back to the relay: stay there until the home network answers again (looked for in the background, relocate.back);
  // was 60 s then a LAN try in front of every request: "lost connection" + the LAN label each minute away from home (owner 2026-12-04)
  if (k.fb && k.via === "lan" && k.relay && relayable(path, method)) { relocate.back(k); const j = await viaRelay(k, path, method, body); if (path === "/state" && k === cur) cachedAt = 0; return j; }
  let r; const t0 = Date.now();
  const rel = k.via !== "lan", out = rel ? wireOut(path, body) : body;
  // relay writes time out (45 s): a half-dead PUT must fail so the save bar shows, not block putQ for minutes
  try { r = await fetch(base(k) + path, { method, headers: { "X-KG-Token": k.token, "X-KG-Name": KG_NAME, "Content-Type": "application/json" }, body: out ? JSON.stringify(out) : undefined, signal: direct(k) ? quick(15000) : method === "GET" ? undefined : quick(45000) }); }
  catch (e) {
    // a browser on a network that filters one name of the shared relay: the other name, once (a fast failure only for a write)
    if (!APP && rel && !again && relayOf.swap(relayOf(k)) !== relayOf(k) && (method === "GET" || Date.now() - t0 < 3000)) { relayOf.alt = !relayOf.alt; return call1(k, path, method, body, 1); }
    const x = errOf("net", APP ? t("e.lost") : null); x.late = Date.now() - t0 > 3000; throw x;   // late = it may have arrived
  }
  if (!again && k.via !== "lan" && (r.status === 403 || r.status === 423) && await relayFix(r, await r.clone().json().catch(() => ({})), k, base(k))) return call1(k, path, method, body, 1);
  const cached = APP && method === "GET" && path === "/state" ? +r.headers.get("X-KG-Cached") || 0 : 0;
  // app: a cached snapshot = the phone did not answer; a LAN kid that can heal treats it as a network failure
  if (cached && k.via === "lan" && canHeal(k) && !body) { const e = errOf("net", t("e.lost")); e.cached = r; throw e; }
  if (APP && method === "GET" && path === "/state" && k === cur) { cachedAt = cached; srvWhy = cached ? r.headers.get("X-KG-Why") || "" : ""; }
  const raw = await r.text().catch(() => ""); let j = {}; try { j = JSON.parse(raw); } catch {}
  // Cloudflare's own error page ("error code: 1101"): the relay worker itself is down, not the phone (INCIDENT 2026-11-17)
  const cf = !r.ok && /error code: (\d{3,4})/i.exec(raw.slice(0, 200));
  if (path === "/state" && k === cur && !cached) srvWhy = j.error === "released" ? "gone:" + (+j.at || 0) : cf ? "cf:" + cf[1] : j.why || (r.status >= 500 && k.via !== "lan" ? "http:" + r.status : "");
  if (cf && k.via === "relay" && k.target === OLD_RELAY) throw errOf("oldRelay");   // dead for good, not "down for now"
  if (cf) throw errOf(t("e.relayDown", "Cloudflare " + cf[1]));
  if (j.error === "released" && j.at) throw errOf("released", t("e.releasedAt", dtFull(+j.at)));
  // parent app: "offline" = its proxy could not reach the phone's address; for a LAN kid that is a network failure (relay fallback)
  if (!r.ok && APP && j.error === "offline" && k.via === "lan") { const x = errOf("net", t("e.lost")); x.late = Date.now() - t0 > 3000; throw x; }
  if (!r.ok) throw errOf(APP && j.error === "offline" ? "offline" : j.error || ("HTTP " + r.status), null, j.retryAt);
  return rel ? wireIn(j) : j;
}
// LAN kid on its relay fallback: once a minute, in the background, check its home-network address (then the others, relocate);
// the phone proves it holds our token. Found = back to the LAN for every request.
relocate.back = function (k) {
  if (relocate.back.busy.has(k) || Date.now() - (k.fbCheck || 0) < 60000) return;
  k.fbCheck = Date.now(); relocate.back.busy.add(k);
  (async () => {
    try {
      const sub = window.crypto && crypto.subtle && k.token, n = sub ? hexOf(crypto.getRandomValues(new Uint8Array(16))) : "";
      const r = await fetch(lanApi(k.target) + "/hello" + (n ? "?n=" + n : ""), { signal: quick(4000) });
      const h = r.ok ? await r.json() : null;
      if (h && h.id === k.id && (!n || (Array.isArray(h.proof) && h.proof.includes(await lanProof(k.token, n))))) { k.fb = 0; if (k === cur) refresh(); return; }
    } catch {}
    try { await relocate(k); } catch {}   // moved to another address: relocate clears fb when it finds it
  })().finally(() => relocate.back.busy.delete(k));
};
relocate.back.busy = new Set();

// LAN kid whose address changed (DHCP, other Wi-Fi): try the addresses it reported before (state.lan, Tailscale ip),
// then the ones in its relay state; still nothing -> state / commands / rules over its relay for a minute at a time.
// Each step is automatic (docs/protocol.md "LAN address heal").
const LAN_PORT = 8770;
// Relay command codes (docs/protocol.md "Command codes"): the relay only sees these, never the names. Same table as K/remote/Wire.kt
// (relay/test/contract.test.mjs checks both + the worker CMDS). Encoded on the way to a relay, decoded in its replies; LAN keeps the names.
const WIRE = {
  aiToken: "ai", note: "nt", refusedDrop: "rd", uiUpdate: "uu", smsPull: "sp", chatPull: "cp", chatClear: "cc", chatFileDel: "cf", chatDel: "cd",
  snapList: "sl", snapUp: "su", snapDel: "sd", snap: "sn", lock: "lk", locate: "lc", message: "ms", ring: "rg",
  openPairing: "op", unpairAll: "ua", unpair: "up", release: "rl", answer: "an", reboot: "rb", tailscaleOff: "to", sosAck: "sa",
  clearData: "cl", update: "ud", totpSet: "ts", wake: "wk", ringStop: "rs", listenStop: "ls", devOff: "d0", devOn: "d1",
  setting: "st", fileUp: "fu", fileDel: "fd", shotUp: "sh", notifPull: "np", tgSet: "gs", tgCode: "gc", tgUnlink: "gu",
  tgOff: "go", pinSet: "ps", pinReset: "pr", pinResetCancel: "pc", support: "sx", supportSay: "sy", adbShell: "ab", shClear: "hc",
  adbTcp: "ap", bankEnd: "be", unlockEnd: "ue", clearCache: "ca", rescan: "re", bgLimit: "bl", bgRestore: "br", fixPerms: "fp", adbAsk: "aw", appOn: "ao",
  selfOpen: "so", tsInstall: "ti", installApk: "ia", histClear: "hz", histExport: "hq", appRemove: "ar", appGet: "ag", apkInstall: "ax",
};
const WIRE_NAME = Object.fromEntries(Object.entries(WIRE).map(([n, c]) => [c, n]));
const wireOut = (path, body) => path === "/cmd" && body && Object.prototype.hasOwnProperty.call(WIRE, body.type) ? { ...body, type: WIRE[body.type] } : body;
const wireIn = j => { for (const f of ["expired", "queue"]) if (j && Array.isArray(j[f])) j[f] = j[f].map(x => x && Object.prototype.hasOwnProperty.call(WIRE_NAME, x.type) ? { ...x, type: WIRE_NAME[x.type] } : x); return j; };
/** The author's shared relay, on by default on paired phones (Relay.DEFAULT_URL in the app). */
const DEFAULT_RELAY = "https://kg-relay.nikhil-s-archive.workers.dev";
// Plan B (docs/decisions/remote.md 2026-11-18): the relay is JSON only; a browser gets this page from the website (SITE /app/, /go)
// and calls the relay cross-origin. RELAY = the relay of the link that opened it (#r=<https origin>), else the last one, else the author's.
const SITE = "https://kidguard.nikhil-s-archive.workers.dev";
const OLD_SITE = "https://kid-guard.pages.dev";
// a link to one part of the website guide, in a new tab (owner 2026-11-20: every step that needs the guide links to it)
const gLink = (id, k = "gd.open") => `<a class="glink" href="${SITE}${lang === "en" ? "/en" : ""}/guide${id ? "#" + id : ""}" target="_blank" rel="noopener">${ic("book-open")} ${t(k)}${ic("external-link")}</a>`;   // links shared before 2026-11-19 (same site)
const httpsOrigin = v => { try { const u = new URL(v); return u.protocol === "https:" ? u.origin : ""; } catch { return ""; } };
let RELAY = DEFAULT_RELAY;
const OLD_RELAY = "https://kidguard.99-hoangtran.workers.dev";   // killed 2026-11-17 (docs/decisions/remote.md): read as DEFAULT_RELAY
const relayOf = k => { const u = relayOf.norm((k && k.target) || RELAY); return relayOf.alt ? relayOf.swap(u) : u; };
relayOf.norm = u => String(u || "").replace(/\/+$/, "") === OLD_RELAY ? DEFAULT_RELAY : u;
try { RELAY = relayOf.norm(httpsOrigin(localStorage.getItem("kg.relay") || "") || RELAY); } catch {}
const setRelay = r => { r = httpsOrigin(r || ""); if (!r) return; RELAY = relayOf.norm(r); try { localStorage.setItem("kg.relay", RELAY); } catch {} };
relayOf.swap = u => u;
/** The relay a pasted / scanned link names: #r=, else (a link to the home site) the page's relay, else the link's own origin (an old relay link). */
const relayOfLink = (u, h) => httpsOrigin(h.get("r") || "") || (u.origin === SITE || u.origin === OLD_SITE || u.origin === location.origin ? RELAY : u.origin);
/** The link that always opens: the website's /go page (core.js goBoot); r= only for a relay other than the author's. */
const goLink = (url, id, token, name, relay) => `${url}/go#c=${encodeURIComponent(id)}&k=${encodeURIComponent(token)}&n=${encodeURIComponent(name || "")}${relay && relay !== DEFAULT_RELAY ? "&r=" + encodeURIComponent(relay) : ""}`;
const lanLink = (base, id, token, name) => `${base}/#lk=${token}&rc=${encodeURIComponent(id)}&ru=${encodeURIComponent(RELAY)}&n=${encodeURIComponent(name || "")}`;
const GO_FRESH = 180000;   // the phone syncs at least every 60 s (screen off); 3 min without = offline
/**
 * Relay /go#c&k&n: ask the relay where the phone is. Same public network + seen lately -> open its LAN page (faster,
 * listen works) with the relay token; Back within 90 s (the LAN page did not load) -> stay on the relay with a toast.
 * Offline -> an error screen with what the relay last saw. Otherwise -> the normal page over the relay.
 */
async function goBoot(h) {
  isRelayOrigin = true;
  const k = { id: h.get("c"), token: h.get("k"), name: h.get("n") || t("kid"), via: "relay", target: RELAY };
  kids = kids.filter(x => !(x.id === k.id && x.via === "relay")).concat(k); save(kids);
  let w = null, err = "";
  try {
    const where = () => fetch(`${relayOf(k)}/c/${encodeURIComponent(k.id)}/where`, { headers: { "X-KG-Token": k.token }, signal: quick(10000) });
    let r = await where();
    w = await r.json().catch(() => null);
    if (!r.ok && w && await relayFix(r, w, k, relayOf(k) + "/c/" + encodeURIComponent(k.id))) { r = await where(); w = await r.json().catch(() => null); }
    if (!r.ok) { err = (w && w.error) || "HTTP " + r.status; w = null; }
  } catch { err = "net"; }
  const key = "kg.go." + k.id, now = Date.now();
  let back = false; try { back = now - (+sessionStorage.getItem(key) || 0) < 90000; } catch {}
  const fresh = w && now - (w.seen || 0) < GO_FRESH;
  if (fresh && w.same && w.lan && !back) {
    try { sessionStorage.setItem(key, String(now)); } catch {}
    location.assign(lanLink(w.lan, k.id, k.token, k.name));   // assign, not replace: Back returns here = "LAN did not load"
    return;
  }
  history.replaceState(null, "", location.pathname);
  if (err === "not paired" || err === "waiting for the phone") return goError(k, null, t("go.unpaired"));
  if (!w) return goError(k, null, t("go.relayErr", err === "net" ? t("e.net") : err));
  if (!fresh) return goError(k, w, w.seen ? t("go.offline", ago(w.seen)) : t("go.never"));
  open(k);
  if (back && w.lan) setTimeout(() => toast("warn|" + t("go.lanFail", w.lan.replace(/^http:\/\//, ""))), 800);
}
function goError(k, w, why) {
  const host = u => u.replace(/^http:\/\//, "");
  const ts = w && w.ts ? `http://${w.ts}:${LAN_PORT}` : "";
  $("#app").innerHTML = head("KidGuard") + `<div class="card">
    <h2>${ic("wifi-off")} ${esc(t("go.h", k.name))}</h2>
    <p><b>${esc(why)}</b></p>
    ${w && w.seen ? `<p class="mute">${esc(t("go.seen", dtFull(w.seen)))}</p>` : ""}
    ${w && w.lan ? `<p class="mute">${esc(t("go.lastLan", host(w.lan)))}</p>` : ""}
    ${w && w.ts ? `<p class="mute">${esc(t("go.ts", w.ts))}</p>` : ""}
    <p class="mute">${t("go.why")}</p>
    <div class="row" style="flex-wrap:wrap;gap:8px">
      <button id="goRetry" class="pri">${ic("refresh-cw")} ${t("go.retry")}</button>
      ${w ? `<button id="goOpen">${ic("eye")} ${t("go.openAnyway")}</button>` : ""}
      ${w && w.lan ? `<a class="lnkbtn" href="${esc(lanLink(w.lan, k.id, k.token, k.name))}">${ic("wifi")} ${t("go.tryLan")}</a>` : ""}
      ${ts ? `<a class="lnkbtn" href="${esc(lanLink(ts, k.id, k.token, k.name))}">${ic("globe")} ${t("go.tryTs")}</a>` : ""}
    </div></div>`;
  $("#goRetry").onclick = () => { try { sessionStorage.removeItem("kg.go." + k.id); } catch {} location.replace(goLink(location.origin, k.id, k.token, k.name, relayOf(k))); };
  if ($("#goOpen")) $("#goOpen").onclick = () => open(k);
}
/** This phone's page opened from /go: save it as a LAN kid with the relay token and its relay creds, then open it. */
async function lanFromGo(h) {
  const token = h.get("lk"), rid = h.get("rc") || "", ru = h.get("ru") || "", name = h.get("n") || t("kid");
  history.replaceState(null, "", location.pathname + location.search);
  let hello = null;
  try { const r = await fetch("/api/hello"); if (r.ok) hello = await r.json(); } catch {}
  if (!hello || !hello.id) return boot();
  const k = { id: hello.id, token, name, via: "lan", target: location.origin };
  if (/^https:\/\//.test(ru) && /^[0-9a-f]{16}$/.test(rid)) k.relay = { url: new URL(ru).origin, id: rid, token };
  const old = kids.find(x => x.via === "lan" && x.id === hello.id);
  if (old) { old.target = location.origin; if (k.relay) old.relay = k.relay; save(kids); return open(old); }   // keeps its own token
  kids = kids.concat(k); save(kids);
  open(k);
}
const canHeal = k => !LOCAL && !!((k.alt && k.alt.length) || k.relay || (APP && window.KGApp.lanFind));
const relayable = (path, method) => (path === "/state" && method === "GET") || (path === "/cmd" && method === "POST") || (path === "/rules" && method === "PUT");
const addrsOf = s => { if (!s) return [];
  const out = []; if (typeof s.lan === "string" && /^http:\/\/[\d.]+:\d+$/.test(s.lan)) out.push(s.lan);
  const ip = s.ts && s.ts.ip; if (typeof ip === "string" && /^100\.[\d.]+$/.test(ip)) out.push(`http://${ip}:${LAN_PORT}`);
  return out; };
async function viaRelay(k, path, method, body, again) {
  const rl = k.relay, b = (APP ? "/k/" + b64u(rl.url) : relayOf.alt ? relayOf.swap(rl.url) : rl.url) + "/c/" + encodeURIComponent(rl.id);
  let r;
  try { r = await fetch(b + path, { method, headers: { "X-KG-Token": rl.token, "X-KG-Name": KG_NAME, "Content-Type": "application/json" }, body: body ? JSON.stringify(wireOut(path, body)) : undefined, signal: quick(15000) }); }
  catch (e) { throw errOf("net", APP ? t("e.lost") : null); }
  const j = await r.json().catch(() => ({}));
  if (!again && (r.status === 403 || r.status === 423) && await relayFix(r, j, rl, b)) return viaRelay(k, path, method, body, 1);
  if (!r.ok) throw errOf(j.error || ("HTTP " + r.status), null, j.retryAt);
  return wireIn(j);
}
// --- per-parent relay tokens (docs/protocol.md "Parents"): 403 join = the saved token is the shared link one; 423 locked = a browser token
// needs the family PIN (12 h). One shared prompt per credential, so many failing calls never stack screens.
const gates = new Map();
function relayFix(r, j, cred, b) {   // -> Promise<boolean>: fixed, the caller retries once
  const w = r.status === 403 && j.error === "join" ? "join" : r.status === 423 && j.error === "locked" ? "unlock" : "";
  if (!w || LOCAL) return Promise.resolve(false);
  return relayGate(cred, b, w, {});
}
function gateErr(j) {
  const e = (j && j.error) || "";
  return e === "bad pin" ? t("gt.bad", j.left) : e === "pin locked" ? t("gt.locked", j.retryAt ? hhmm(j.retryAt) : "?") : e === "invite needed" ? t("gt.inv") : e === "too many parents" ? t("gt.many") : tc("e.", e, t("e.net"));
}
function relayGate(cred, b, what, o) {
  if (gates.has(cred)) return gates.get(cred);
  if (Date.now() - (cred.gateOff || 0) < 60000) return Promise.resolve(false);
  const join = what === "join", optPin = join && o.pinOptional;
  const p = new Promise(done => {
    const old = $("#kgGate"); if (old) old.remove();
    let nm = ""; try { nm = localStorage.getItem("kg.pname") || ""; } catch {}
    const el = document.createElement("div"); el.id = "kgGate"; el.className = "sheet"; el.style.display = "flex"; el.style.zIndex = 70; el.style.background = "var(--bg)";   // nothing of the kid shows behind it
    el.innerHTML = `<div class="dp" role="dialog" aria-modal="true"><h2>${ic("key-round")} ${t(join ? "jn.h" : "ul.h")}</h2><p class="mute">${t(join ? "jn.p" : "ul.p")}</p>
      ${join ? `<input id="gN" autocomplete="off" maxlength="30" placeholder="${esc(t("jn.name"))}" aria-label="${esc(t("jn.name"))}" value="${esc(nm || KG_NAME)}" style="width:100%;margin-bottom:10px">` : ""}
      ${optPin ? "" : `<input id="gP" type="password" inputmode="numeric" maxlength="8" autocomplete="off" placeholder="${esc(t("jn.pin"))}" aria-label="${esc(t("jn.pin"))}" style="width:100%;margin-bottom:6px">`}
      <p class="err" id="gE" role="alert"></p>
      <div class="row"><button class="pri sp" id="gGo">${ic("check")} ${t(join ? "jn.go" : "ul.go")}</button><button id="gNo">${t("cancel")}</button></div></div>`;
    document.body.appendChild(el);
    const end = v => { el.remove(); gates.delete(cred); done(v); }, say = m => { $("#gE").textContent = m; };
    $("#gNo").onclick = () => { cred.gateOff = Date.now(); end(false); };
    const go = async () => {
      const btn = $("#gGo"), pin = $("#gP") ? $("#gP").value : "", name = join ? $("#gN").value.trim() : "";
      if (btn.disabled) return;
      if (join && !name) return say(t("jn.needName"));
      if (!optPin && !/^\d{4,8}$/.test(pin)) return say(t("pe.bad pin"));
      say(""); btn.disabled = true;
      try {
        const r = await fetch(b + (join ? "/join" : "/unlock"), { method: "POST", headers: { "Content-Type": "application/json", "X-KG-Token": cred.token, "X-KG-Name": KG_NAME }, body: JSON.stringify(join ? { name, kind: APP ? "app" : "web", pin } : { pin }) });
        const j = await r.json().catch(() => ({}));
        if (r.ok) { if (join && j.token) { cred.token = j.token; cred.own = 1; try { localStorage.setItem("kg.pname", name); } catch {} save(kids); if (!LOCAL) auth.syncPutNow(); toast("ok|" + t("jn.ok", name)); } return end(true); }
        say(gateErr(j));
      } catch { say(t("e.net")); }
      btn.disabled = false;
    };
    $("#gGo").onclick = go;
    el.onkeydown = e => { if (e.key === "Enter") go(); };
    const f = $("#gN") || $("#gP"); if (f) f.focus();
  });
  gates.set(cred, p);
  return p;
}
// Once per page load per relay credential: while no parent has an own token the shared one still works and never answers 403 join,
// so ask the relay who we are; no row with me:true = we hold the shared token -> offer the join screen (dismissed: asked again next load).
async function relayMigrate(k) {
  const cred = k.via === "relay" ? k : k.relay;
  if (!cred || cred.migTry || LOCAL) return;
  if (cred.own && k.via === "relay") return;
  cred.migTry = 1;
  const b = k.via === "relay" ? base(k) : (APP ? "/k/" + b64u(cred.url) : cred.url) + "/c/" + encodeURIComponent(cred.id);
  try {
    const r = await fetch(b + "/parents", { headers: { "X-KG-Token": cred.token, "X-KG-Name": KG_NAME }, signal: quick(10000) });
    // our own minted token was evicted by the worker (KM_PENDING): drop it, the next page load mints a new one (relayTry is per load: no loop if mint itself 401s)
    if (r.status === 401 && cred.own && k.via !== "relay" && k.relay === cred) { delete k.relay; save(kids); return; }
    if (!r.ok) return;   // 401 / 404 / older relay: nothing to do (403 join and 423 are handled by the normal calls)
    const j = await r.json().catch(() => null);
    if (!j || !Array.isArray(j.parents)) return;
    const me = j.parents.find(p => p.me);
    // a relay token the phone minted for this LAN page: opens once with the family PIN when connecting over relay
    if (me) { if (me.lk && k.via !== "lan" && await relayGate(cred, b, "unlock", {})) { lastSig = ""; if (k === cur) refresh(); } return; }
    if (cred.own) return;
    if (await relayGate(cred, b, "join", { pinOptional: j.pinKnown === false })) { lastSig = ""; if (k === cur) refresh(); }
  } catch {}
}
const healing = new Map();
// /api/hello?n= proof (LanName.proof): HMAC-SHA256(key = sha256-hex(token), "kg-lan:" + n). Only where crypto.subtle
// exists (the parent app's localhost page); a plain-http browser page already sends its token in the clear.
const hexOf = b => Array.from(new Uint8Array(b), x => x.toString(16).padStart(2, "0")).join("");
async function lanProof(token, n) {
  const enc = new TextEncoder();
  const h = hexOf(await crypto.subtle.digest("SHA-256", enc.encode(token)));
  const key = await crypto.subtle.importKey("raw", enc.encode(h), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return hexOf(await crypto.subtle.sign("HMAC", key, enc.encode("kg-lan:" + n)));
}
function relocate(k) {
  if (healing.has(k)) return healing.get(k);
  if (Date.now() - (k.healAt || 0) < 20000) return Promise.resolve(false);
  k.healAt = Date.now();
  const tried = new Set([k.target]);
  const probe = async u => {
    if (!u || tried.has(u)) return false;
    tried.add(u);
    try {
      const sub = window.crypto && crypto.subtle && k.token;
      const n = sub ? hexOf(crypto.getRandomValues(new Uint8Array(16))) : "";
      const r = await fetch(lanApi(u) + "/hello" + (n ? "?n=" + n : ""), { signal: quick(4000) });
      const h = r.ok ? await r.json() : null;
      // the old IP may now be someone else's device answering with the (public) id: it must prove it holds our token
      const proven = !n || (Array.isArray(h && h.proof) && h.proof.includes(await lanProof(k.token, n)));
      if (h && h.id === k.id && proven) { try { window.KGApp && KGApp.lanMoved && KGApp.lanMoved(k.id, u); } catch {} const from = k.target; k.target = u; k.alt = [from, ...(k.alt || [])].filter(x => x !== u).slice(0, 4); k.fb = 0; save(kids); toast("ok|" + t("lan.moved", u.replace(/^http:\/\//, ""))); return true; }
    } catch {}
    return false;
  };
  const p = (async () => {
    for (const u of k.alt || []) if (await probe(u)) return true;
    // parent app: the kid advertises itself on the Wi-Fi (NSD, LanName.kt); the app looks in the background and proves
    // the address with the token; "" = still looking, "none" = nothing / no Wi-Fi (no wait then)
    if (APP && window.KGApp.lanFind) for (let i = 0; i < 8; i++) {
      let u = "none"; try { u = String(KGApp.lanFind(k.id) || ""); } catch {}
      if (u === "none") break;
      if (u && /^http:\/\/[0-9.]+:\d+$/.test(u)) { if (await probe(u)) return true; break; }
      await new Promise(r => setTimeout(r, 1500));
    }
    if (k.relay) { try { const j = await viaRelay(k, "/state", "GET"); for (const u of addrsOf(j && j.state)) if (await probe(u)) return true; } catch {} }
    return false;
  })().finally(() => healing.delete(k));
  healing.set(k, p);
  return p;
}
const REPLAY_OK = new Set(["lock", "locate", "wake", "ringStop", "listenStop", "sosAck", "setting", "devOn", "devOff", "openPairing"]);
async function call(k, path, method = "GET", body) {
  // a command the kid's app is too old for: never sent (it would be ignored), the parent is offered the update (NEED, kid.js)
  if (path === "/cmd" && method === "POST" && body && k === cur && typeof needOf === "function") {
    const v = needOf("cmd", body.type); if (v) { needAsk(v); throw new Error(t("need.short", v)); }
  }
  try { return await call1(k, path, method, body); }
  catch (e) {
    if (!e.net || k.via !== "lan" || !canHeal(k) || viewDay) throw e;
    // a LAN command that died mid-way (late) may already have run (reboot / release / update cut the link, a slow release
    // outlives the 15 s abort): then only harmless-twice ones are retried on another address or the relay.
    // A fast failure (no route, refused) never reached the phone: retried as before.
    if (e.late && path === "/cmd" && method === "POST" && !REPLAY_OK.has(body && body.type)) { const m = errOf("net", t("e.maybeSent")); m.maybe = true; throw m; }
    if (await relocate(k)) return call1(k, path, method, body);
    if (k.relay && relayable(path, method)) {
      try { const j = await viaRelay(k, path, method, body); if (path === "/state" && k === cur) cachedAt = 0; if (!k.fb) toast("warn|" + t("lan.viaRelay")); k.fb = Date.now(); return j; } catch {}
    }
    if (e.cached) { if (k === cur) cachedAt = +e.cached.headers.get("X-KG-Cached") || 0; return e.cached.json().catch(() => ({})); }
    throw e;
  }
}
/** After a LAN state: remember the phone's other addresses and (once per page load) its relay credentials. */
function learnAddrs(k, s) {
  if (!k || k.via !== "lan" || LOCAL || !s || k.fb) return;
  const alt = [...new Set([...addrsOf(s), ...(k.alt || [])])].filter(u => u !== k.target).slice(0, 4);
  let dirty = JSON.stringify(alt) !== JSON.stringify(k.alt || []);
  if (dirty) k.alt = alt;
  const url = typeof s.relay === "string" && /^https:\/\//.test(s.relay) ? s.relay : "";
  if (!url && k.relay) { delete k.relay; dirty = true; }
  if (dirty) save(kids);
  // once per page load, also when the url is the same: the phone may have a new relay id (re-pointed / reset), and stale
  // credentials sent push + the relay fallback to a dead id (owner 2026-11-16: alerts ~20 min late)
  if (url && !k.relayTry) {
    k.relayTry = 1;   // the same url again: the phone keeps its relay id/token and just returns them (not logged)
    call1(k, "/cmd", "POST", { type: "relay", url }).then(async r => {
      if (!r || !/^[0-9a-f]+$/.test(r.id || "")) return;
      const org = new URL(url).origin, o = k.relay || {};
      // a newer phone (`mint`) never hands out its own relay token (audit 2026-11-20): it asks the relay for a parent token of
      // ours, locked until the family PIN opens it once (relayMigrate). Only when we have none for this relay id yet.
      if (r.mint) {
        if (o.own && o.url === org && o.id === r.id) return;
        const m = await call1(k, "/cmd", "POST", { type: "relay", url, mint: true, kind: APP ? "app" : "web" }).catch(() => null);
        if (m && m.own && /^[0-9a-f]{48}$/.test(m.token || "")) { k.relay = { url: org, id: r.id, token: m.token, own: 1 }; save(kids); if (!LOCAL) auth.syncPutNow(); if (k === cur) relayMigrate(k); }
        return;
      }
      if (/^[0-9a-f]{48}$/.test(r.token || "")) {   // an older phone: its shared token (joined with the PIN on first use)
        const nr = { url: org, id: r.id, token: r.token };
        if (o.url !== nr.url || o.id !== nr.id || (o.token !== nr.token && !o.own)) { k.relay = nr; save(kids); }   // an own parent token is kept: the phone only knows the shared one
      }
    }).catch(() => {});
  }
}

// --- boot ---------------------------------------------------------------
async function boot() {
  if (navLvl()) try { history.replaceState(null, ""); } catch {}   // a reload keeps the old entry state
  if (APP) return appBoot();
  if (LOCAL) return localBoot();
  // a link from the child: #c=<id>&k=<token>&n=<name>[&r=<relay>] (also accept ? fallback if scanner stripped #)
  const rawHash = location.hash.slice(1) || location.search.slice(1);
  const h = new URLSearchParams(rawHash);
  if (h.get("r")) setRelay(h.get("r"));
  // QR from the child's screen: #pair=<6 digits> prefills the code; drop the hash so a reload does not reuse it
  const pc = /^\d{6}$/.test(h.get("pair") || "") ? h.get("pair") : "";
  if (h.has("pair")) history.replaceState(null, "", location.pathname);
  // from a relay /go link: this phone's own page with the relay token (also a LAN token on the phone)
  if (h.get("mv")) { const l = xfer.of(h); history.replaceState(null, "", location.pathname + location.search); if (l) { isRelayOrigin = true; return xfer.screen(l); } }
  if (h.get("inv") && h.get("rc")) { const o = inviteOf(h); if (o) { history.replaceState(null, "", location.pathname + location.search); isRelayOrigin = true; return inviteScreen(o); } }
  if (/^[0-9a-f]{48}$/.test(h.get("lk") || "")) return lanFromGo(h);
  if (location.pathname === "/go" && h.get("c") && h.get("k")) return goBoot(h);
  if (h.get("c") && h.get("k")) {
    isRelayOrigin = true;
    const k = { id: h.get("c"), token: h.get("k"), name: h.get("n") || t("kid"), via: "relay", target: relayOf.norm(RELAY) };
    kids = kids.filter(x => !(x.id === k.id && x.via === "relay")).concat(k); save(kids);
    history.replaceState(null, "", location.pathname);
    return open(k);
  }
  let hello = null;
  try { const r = await fetch("/api/hello"); if (r.ok) hello = await r.json(); } catch {}
  if (hello) {  // served by the child itself
    const k = kids.find(x => x.via === "lan" && x.id === hello.id);
    if (k) return open(k);
    return pairScreen(hello, undefined, pc);
  }
  isRelayOrigin = true;
  if (pc && anyOk()) return addScreen.far(pc);   // the kid's QR opened by a camera: an https page can't reach the LAN, so the relay
  if (auth.get()) await auth.syncPull(true);
  const relayKids = kids.filter(k => k.via === "relay");
  if (relayKids.length >= 1) return open(boot.last(relayKids));
  listScreen(relayKids);
}
boot.last = list => {
  let key = ""; try { key = localStorage.getItem("kg.lastKid") || ""; } catch {}
  return (key && list.find(k => (k.via || "") + ":" + (k.id || "") === key)) || list[0];
};

// kid list row: name, then (once the state arrives) online dot + last seen + battery (A5.10)
const kidRow = (k, i) => `<div class="card row kr" role="button" tabindex="0" data-i="${i}"><span class="sp" style="min-width:0"><b>${ic("user")} ${esc(k.name)}</b><span class="mute kb" data-kb="${i}" style="display:block">${APP ? (k.via === "lan" ? t(k.fb ? "via.lanFb" : "via.lan") : "relay") : "&nbsp;"}</span></span><button type="button" class="ghost kx" data-x="${i}" aria-label="${esc(t("kid.more", k.name))}">${ic("ellipsis")}</button>${ic("chevron-right")}</div>`;
// kids found gone by kidBrief: removing them needs no typed word
kidRow.gone = new WeakSet();
// owner 2026-11-20: tap the row = open; the ... menu holds what can be done from the list (rename here, remove)
kidRow.wire = list => {
  $("#app").querySelectorAll(".kr[data-i]").forEach(r => {
    const k = list[+r.dataset.i];
    r.onclick = () => open(k);
    r.onkeydown = e => { if (e.target === r && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); open(k); } };
    const x = r.querySelector(".kx"); if (x) x.onclick = e => { e.stopPropagation(); kidRow.menu(k); };
  });
};
kidRow.menu = async k => {
  const m = await sheet(`<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("user", esc(k.name))}<div class="list">${navRow('data-km="ren"', "notebook-pen", t("rp.ren"), t("kid.renSub"))}${APP && k.via === "lan" && k.relay ? navRow('data-km="rel"', "globe", t("kid.toRelay"), t("kid.toRelaySub")) : ""}${APP && k.via === "relay" && k.lan ? navRow('data-km="lan"', "wifi", t("kid.toLan"), t("kid.toLanSub")) : ""}${navRow('data-km="del"', "trash-2", t("kid.del"))}</div></div>`,
    (pop, done) => pop.querySelectorAll("[data-km]").forEach(b => b.onclick = () => done(b.dataset.km)));
  if (m === "ren") {
    let n = "";
    const inp = `<input id="askKn" maxlength="30" value="${esc(k.name)}" aria-label="${esc(t("kid.renSub"))}" style="width:100%;margin-bottom:12px">`;
    if (!(await ask(t("kid.renP"), t("rp.ren"), false, "", inp, () => !!(n = ($("#askKn") || {}).value?.trim() || ""))) || !n || n === k.name) return;
    k.name = n; save(kids); toast("ok|" + t("watch.renDone"));
  } else if (m === "del") { if (!(await dropKid(k, kidRow.gone.has(k)))) return; }
  // owner 2026-12-04: a kid that is rarely on the home network: the relay only (no LAN try first), and back again.
  // The phone keeps both; only this list entry changes (the LAN address is kept in k.lan for the way back).
  else if (m === "rel" && k.via === "lan" && k.relay) {
    const rl = k.relay;
    k.lan = { target: k.target, id: k.id, token: k.token, alt: k.alt };
    Object.assign(k, { via: "relay", target: rl.url, id: rl.id, token: rl.token }); if (rl.own) k.own = 1; else delete k.own;
    delete k.relay; delete k.alt; k.fb = 0; save(kids); toast("ok|" + t("kid.viaDone"));
  } else if (m === "lan" && k.via === "relay" && k.lan) {
    const l = k.lan, rl = { url: k.target, id: k.id, token: k.token }; if (k.own) rl.own = 1;
    Object.assign(k, { via: "lan", target: l.target, id: l.id, token: l.token, relay: rl }); if (l.alt) k.alt = l.alt;
    delete k.lan; delete k.own; save(kids); toast("ok|" + t("kid.viaDone"));
  } else return;
  reScreen ? reScreen() : boot();
};
// a saved kid that can't come back by itself: paired with the killed relay, released (relay says "released"), or the relay no longer knows us
const deadKid = (k, raw) => (k.via === "relay" && k.target === OLD_RELAY) || raw === "released" || raw === "not paired";
// INCIDENT 2026-11-20: the released phone could not tell the relay to forget it. Its last state has a "released" event and it went quiet
// right after (no later releaseFail, last sync <= 2 min after it, silent 3 min since): returns the event time, else 0. Same rule as the parent app (Logic.releasedQuietly).
deadKid.rel = (s, seen) => {
  const ev = (s && s.events) || [], rel = Math.max(0, ...ev.filter(e => e.kind === "released").map(e => +e.t || 0)), now = Date.now();
  if (!rel || ev.some(e => e.kind === "releaseFail" && +e.t >= rel)) return 0;
  return (+seen || 0) <= rel + 12e4 && now - rel > 18e4 && now - (+seen || 0) > 18e4 ? rel : 0;
};
// remove a kid from this device (settings "Xoá máy này khỏi app" and the list's ... menu)
async function dropKid(k, dead, auto) {
  if (!auto && !(await ask(t(k.via === "relay" && !dead ? "forget.askRelay" : APP ? "forget.askApp" : "forget.askWeb", k.name), APP ? t("delete") : t("forget"), true, k.via === "relay" && !dead ? t("forget.word") : ""))) return false;
  if (k === cur) { screenStop(); if (typeof earStop === "function") earStop(); cur = null; clearInterval(timer); }
  kids = kids.filter(x => x !== k); save(kids, true);
  if (!LOCAL && auth.get()) { try { await Promise.race([auth.syncPutNow(), new Promise(s => setTimeout(s, 2500))]); } catch {} }
  // its cached photos / chat thumbs on this device go too (IndexedDB "kgchat": "<kid>/..", "snap/<kid>/..", "snapf/..", "snapl/..")
  thDb().then(d => { if (d) try { const o = d.transaction("th", "readwrite").objectStore("th"); ["", "snap/", "snapf/", "snapl/"].forEach(p => o.delete(IDBKeyRange.bound(p + k.id + "/", p + k.id + "/\uffff"))); } catch {} });
  return true;
}
// Removing controls (release / unpair all) also forgets this paired device here: at once when the phone answers "ok",
// or when a queued relay command is later confirmed / the kid is found released. A failed or expired command keeps it.
const goneKey = k => "kg.gone." + (k.via || "") + ":" + (k.id || "");
const markGonePending = k => { try { localStorage.setItem(goneKey(k), String(Date.now())); } catch {} };
const clearGonePending = k => { try { localStorage.removeItem(goneKey(k)); } catch {} };
const gonePending = k => { try { return !!localStorage.getItem(goneKey(k)); } catch { return false; } };
async function forgetGone(k) {
  if (!k || !kids.includes(k)) { clearGonePending(k || {}); return false; }
  clearGonePending(k);
  const wasCur = k === cur;
  if (!(await dropKid(k, true, true))) return false;
  if (wasCur) { navDown(0); boot(); }
  else if (reScreen) reScreen();
  return true;
}
async function kidBrief(list) {
  const root = $("#app");
  await Promise.all(list.map(async (k, i) => {
    const el = () => { const e = root.querySelector(`[data-kb="${i}"]`); return e && e.isConnected ? e : null; };
    // remove sits in every row's ... menu (kidRow.menu); a live relay kid asks for the typed word, a kid found gone here does not
    const bin = dead => { if (dead) kidRow.gone.add(k); };
    bin(deadKid(k));
    try {
      const j = await call(k, "/state"), s = j.state !== undefined ? j.state : j;
      if (!s) { if (deadKid(k)) return el() && (el().innerHTML = `${dot("bad")} ${t("kb.oldRelay")}`); return el() && (el().innerHTML = `${dot("")} ${t("kb.never")}`); }
      const seen = j.state !== undefined ? +j.seen || 0 : s.t, on = k.via === "lan" ? Date.now() - s.t < 30000 : seen && Date.now() - seen < 120000;
      if (k.via === "relay" && deadKid.rel(s, seen)) { if (gonePending(k)) return setTimeout(() => forgetGone(k), 0); if (el()) el().innerHTML = `${dot("bad")} ${t("kb.released")}`; return bin(true); }
      if (el()) el().innerHTML = deadKid(k) ? `${dot("bad")} ${t("kb.oldRelay")}` : `${dot(on ? "on" : "bad")} ${on ? t("ov.online") : t("ov.offline", ago(seen || s.t))} · ${ic("battery-full")} ${+s.battery}%${s.charging ? ic("zap") : ""}`;
      if (!on && Date.now() - (seen || s.t || 0) > 864e5) bin(deadKid(k));
    } catch (e) {
      const gone = deadKid(k, e && e.raw);
      if (gone && gonePending(k)) return setTimeout(() => forgetGone(k), 0);
      if (el()) el().innerHTML = `${dot("bad")} ${gone ? t(k.target === OLD_RELAY ? "kb.oldRelay" : e.raw === "released" ? "kb.released" : "kb.notPaired") : t("kb.noAnswer")}`;
      if (gone) bin(true);
    }
  }));
}
// --- app mode: kid list, add-kid ---------------------------------------------
async function appBoot(showList) {
  save(kids, true);   // tell the app the current list once on load
  { const _a = auth.get(); if (_a && _a.username && _a.token) kgCall("subSetAuth", httpsOrigin(_a.url || "") || DEFAULT_RELAY, _a.username, _a.token); else kgCall("subSetAccount", ""); }
  reScreen = () => appBoot(showList);
  if (!LOCAL && !auth.get()) return auth.gateScreen(() => appBoot(showList));
  const list0 = homeKids();
  if (!LOCAL) {
    if (list0.length === 0) {
      await auth.syncPull(true);
      if (!auth.get()) return auth.gateScreen(() => appBoot(showList));
    } else {
      // Validate saved session in the background so offline phones still open saved kids immediately,
      // while an expired/revoked session (401 unauthorized) clears kg.auth and returns to login.
      auth.syncPull(true).then(() => {
        if (!LOCAL && !auth.get() && !$("#gaGo")) {
          gen++; clearInterval(timer);
          if (typeof screenStop === "function") screenStop();
          if (typeof earStop === "function") earStop();
          cur = null;
          auth.gateScreen(() => appBoot(showList));
        }
      });
    }
  }
  const list = homeKids();
  if (!showList && appOpenKid()) return;
  if (!showList && list.length >= 1) return open(boot.last(list));
  $("#app").innerHTML = head("KidGuard") + auth.card() + (list.length ? list.map((k, i) =>
    kidRow(k, i)).join("")
    : `<div class="card empty"><span class="e">${ic("inbox")}</span><p>${t("app.none")}</p></div>`) +
    `<div class="row">${list.length > 1 ? `<button class="pri sp" id="ovGo">${ic("layout-grid")} ${t("ovN", list.length)}</button>` : ""}<button class="${list.length > 1 ? "" : "pri "}sp" id="addKid">${ic("plus")} ${t("addKid")}</button></div>`;
  auth.wire();
  kidRow.wire(list);
  kidBrief(list);
  $("#addKid").onclick = addScreen;
  if ($("#ovGo")) $("#ovGo").onclick = () => overview(list, () => appBoot(true));
}
// parent app: a notification tap names one kid (KGApp.takeOpen() -> {target, id}, given once); the app also calls this on a running page
function appOpenKid() {
  let o = null;
  try { o = JSON.parse(window.KGApp && KGApp.takeOpen ? KGApp.takeOpen() || "null" : "null"); } catch {}
  const k = o && kids.find(x => x.target === o.target && x.id === o.id);
  if (k && k !== cur) { open(k); return true; }
  if (!k && KGApp.takeSettings && KGApp.takeSettings() === "true") { goAppSettings(); return true; }
  return false;
}
window.kgAppOpen = appOpenKid;
// Pair from anywhere (docs/protocol.md "Pair over relay"): the code on the kid's screen also works through the relay, no shared Wi-Fi.
// The page talks to the relay it was served from (a browser) or the default relay (the app, via its proxy). A paired phone offers it too (0.9.58) while it is on the default relay: then the PIN fields carry its PIN.
// own relay (owner 2026-11-20: the web / app had no place to type it): the "Own relay" field, else this page's relay
const anyBase = () => { const o = httpsOrigin(($("#aR") || {}).value || "").replace(/\/$/, ""); return APP ? "/k/" + b64u(o || DEFAULT_RELAY) : o || RELAY; };
const anyOk = () => APP || (location.protocol === "https:" && isRelayOrigin && !!(window.crypto && crypto.subtle));
const anyHex = n => [...crypto.getRandomValues(new Uint8Array(n))].map(b => b.toString(16).padStart(2, "0")).join("");
const anySha = async x => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(x)))].map(b => b.toString(16).padStart(2, "0")).join("");
const anyCard = () => `<div class="card"><h2>${ic("globe")} ${t("any.h")}</h2><p class="mute">${t("any.p")}</p>
  <div class="pairf"><input id="ac" inputmode="numeric" maxlength="6" placeholder="123456" aria-label="${esc(t("pair.code"))}">
  <input id="an" placeholder="${esc(t("pair.name"))}" value="${esc(t("kid"))}" aria-label="${esc(t("pair.name"))}"></div>
  <p style="margin:12px 0 2px">${ic("key-round")} <b>${t("any.pin")}</b></p><p class="mute" style="margin:0 0 6px">${t("any.pinP")}</p>
  <div class="pairf"><input id="ap1" type="password" inputmode="numeric" maxlength="8" autocomplete="new-password" placeholder="${esc(t("any.pin1"))}" aria-label="${esc(t("any.pin1"))}">
  <input id="ap2" type="password" inputmode="numeric" maxlength="8" autocomplete="new-password" placeholder="${esc(t("pair.pin2"))}" aria-label="${esc(t("pair.pin2"))}">
</div>
  <details class="ownr"${!APP && RELAY !== DEFAULT_RELAY ? " open" : ""}><summary>${ic("link")} <span class="sp">${t("any.own")}</span>${ic("chevron-down")}</summary><p class="mute">${t("any.ownP")} ${gLink("relay", "gd.relay")}</p>
  <input id="aR" type="url" inputmode="url" autocapitalize="off" spellcheck="false" placeholder="https://kg-relay.nikhil-s-archive.workers.dev" aria-label="${esc(t("any.own"))}" value="${!APP && RELAY !== DEFAULT_RELAY ? esc(RELAY) : ""}"></details>
  <button class="pri" id="aGo" style="width:100%;margin-top:12px">${ic("globe")} ${t("pair.go")}</button><p class="err" id="eA"></p></div>`;
function anyWire() {
  const go = $("#aGo"); if (!go) return;
  const idle = go.innerHTML, say = m => { $("#eA").textContent = m; };
  const busy = (on, label) => { go.disabled = on; go.setAttribute("aria-busy", on ? "true" : "false"); go.innerHTML = on ? `<i class="spin"></i> ${label}` : idle; document.querySelectorAll("#aGo, #ac, #an, #ap1, #ap2").forEach(i => i.disabled = on); };
  const wait = ms => new Promise(z => setTimeout(z, ms));
  go.onclick = async () => {
    if (go.disabled) return;
    say("");
    const code = $("#ac").value.trim(), a = $("#ap1").value, name = $("#an").value.trim() || t("kid");
    if (!/^\d{6}$/.test(code)) return say(t("pe.wrong code"));
    if (!/^\d{4,8}$/.test(a)) return say(t("pe.bad pin"));
    if (a !== $("#ap2").value) return say(t("pe.mismatch"));
    const ownR = ($("#aR") || {}).value || "";
    if (ownR.trim() && !httpsOrigin(ownR.trim())) return say(t("any.ownBad"));
    const fail = j => say(hasT("pe." + (j && j.error)) ? t("pe." + j.error, Math.ceil(((j && j.wait) || 60000) / 60000)) : t("pe.fail", String((j && j.error) || "?").slice(0, 40)));
    busy(true, t("any.busy"));
    try {
      const ticket = anyHex(16), b = anyBase();
      let r = await fetch(b + "/p/" + code + "/join", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ th: await anySha(ticket), newPin: a, pin: a, name }), signal: quick(15000) });   // new phone: sets it; paired phone: checks it
      if (!r.ok) return fail(await r.json().catch(() => ({})));
      // the kid's phone answers within a few seconds while its screen is on; it keeps nothing until this page has the link
      for (let end = Date.now() + 45000; Date.now() < end; await wait(1500)) {
        if (!go.isConnected) return;   // the parent left this screen: do not open the kid on top of whatever is showing now
        r = await fetch(b + "/p/" + code + "/result" + (APP ? "?kind=app" : ""), { headers: { "X-KG-Ticket": ticket }, signal: quick(15000) });
        if (!go.isConnected) return;
        const j = await r.json().catch(() => ({}));
        if (r.ok && j.token) return anyDone(j, name);
        if (!r.ok) return fail(j);
      }
      say(t("any.timeout"));
    } catch { const o = httpsOrigin(ownR.trim()); say(o ? t("any.ownNet", o.replace(/^https:\/\//, "")) : t("any.fail")); } finally { if ($("#aGo")) busy(false); }
  };
}
// same result as a relay link (addRelayLink): a kid via the relay, opened at once
function anyDone(j, name) {
  if (!APP && j.url) setRelay(j.url);   // this browser's relay from now on (a new tab / the next kid)
  const k = { id: j.id, token: j.token, name, via: "relay", target: j.url, own: 1, savedAt: Date.now() };
  kids = kids.filter(x => !(x.id === k.id && x.via === "relay")).concat(k); save(kids); if (!LOCAL) auth.syncPutNow(); open(k);
}
// "Add a kid" has a list behind it: a back arrow at the top + one history entry, so Android Back returns to the list
// (popstate in overview.js) instead of closing the parent app (owner 2026-11-20: the only back button sat at the bottom)
function addScreen() {   // addScreen.on = it is showing (no new top-level names: check-assets ceiling)
  if (!auth.require(addScreen)) return;
  const keep = [($("#addr") || {}).value || "", ($("#rlink") || {}).value || ""]; reScreen = addScreen;
  addScreen.enter();
  // one QR does every way (owner 2026-11-20): scan + the code first; typing an address / pasting a link folded under "Other ways"
  const fold = anyOk() && !keep[0] && !keep[1];
  $("#app").innerHTML = head(t("addKid"), true) + `
  ${APP ? `<div class="card"><h2>${ic("scan-line")} ${t("scan.h")}</h2><p class="mute">${t("scan.p")}</p><div class="row" style="gap:8px;flex-wrap:wrap"><button class="pri" id="scanGo">${ic("scan-line")} ${t("scan.go")}</button><button id="scanImg">${ic("image")} ${t("scan.img")}</button></div></div>`
    : `<div class="card"><h2>${ic("scan-line")} ${t("scan.h")}</h2><p class="mute">${t("scan.p")}</p><div class="row" style="gap:8px;flex-wrap:wrap">${"BarcodeDetector" in window && navigator.mediaDevices && navigator.mediaDevices.getUserMedia ? `<button class="pri" id="scanCam">${ic("scan-line")} ${t("scan.cam")}</button>` : ""}<button id="scanFileBtn">${ic("image")} ${t("scan.file")}</button><input type="file" id="scanFile" accept="image/*" hidden></div></div>`}
  ${anyOk() ? anyCard() : ""}
  ${fold ? `<details class="more"><summary><b>${t("add.other")}</b></summary>` : ""}
  <div class="card"><h2>${ic("wifi")} ${t("add.lanH")}</h2>
    <p class="mute">${t("add.lanP")}</p>
    <div class="pairf"><input id="addr" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="192.168.1.5" aria-label="${esc(t("add.addr"))}" value="${esc(keep[0])}"><button class="pri" id="lanGo">${ic("link")} ${t("add.connect")}</button></div><p class="err" id="e1"></p>
    ${APP ? "" : `<p class="mute">${ic("lightbulb")} ${t("add.sameOrigin")}</p>`}</div>
  <div class="card"><h2>${ic("globe")} ${t("add.relayH")}</h2>
    <p class="mute">${t("add.relayP")}</p>
    <div class="pairf"><input id="rlink" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="${esc(t("add.relayPh"))}" aria-label="${esc(t("add.relayLink"))}" value="${esc(keep[1])}"><button class="pri" id="rGo">${ic("globe")} ${t("add")}</button></div><p class="err" id="e2"></p></div>
  ${fold ? "</details>" : ""}
`;
  addScreen.bk();
  $("#lanGo").onclick = () => {
    let a = $("#addr").value.trim().replace(/^https?:\/\//i, "").replace(/\/.*$/, "");
    if (!/^[A-Za-z0-9.-]+(:\d{1,5})?$/.test(a)) return $("#e1").textContent = t("add.badAddr");
    lanHello("http://" + (a.includes(":") ? a : a + ":8770"));
  };
  anyWire();
  if ($("#rGo")) $("#rGo").onclick = () => { if (!addRelayLink($("#rlink").value)) $("#e2").textContent = t("add.badLink"); };
  if ($("#scanGo")) $("#scanGo").onclick = () => { try { KGApp.scanQr(); } catch { toast("err|" + t("scan.none")); } };
  if ($("#scanImg")) $("#scanImg").onclick = () => { try { KGApp.scanImg(); } catch { toast("err|" + t("scan.none")); } };
  if ($("#scanCam")) $("#scanCam").onclick = () => auth.scanCam();
  if ($("#scanFileBtn")) $("#scanFileBtn").onclick = () => { if (!("BarcodeDetector" in window)) return toast("err|" + t("scan.noBrowser")); $("#scanFile").click(); };
  if ($("#scanFile")) $("#scanFile").onchange = e => auth.scanFile(e.target.files && e.target.files[0]);
}
addScreen.enter = () => { if (!addScreen.on) { addScreen.on = true; try { if (!navLvl()) history.pushState({ kg: 1, add: 1 }, ""); } catch {} } };
addScreen.bk = () => { $("#appSetBack").onclick = () => { if (history.state && history.state.add) history.back(); else { addScreen.on = false; APP ? appBoot(true) : boot(); } }; };
// "Pair from anywhere" alone, the code filled in: only the PIN is left (miss = the kid's phone was not found on this Wi-Fi)
addScreen.far = (code, miss) => {
  if (!auth.require(() => addScreen.far(code, miss))) return;
  addScreen.enter(); reScreen = () => addScreen.far(code, miss);
  $("#app").innerHTML = head(t("addKid"), true) + (miss ? `<p class="mute">${ic("wifi-off")} ${t("pk.miss")}</p>` : "") + anyCard();
  addScreen.bk(); anyWire();
  $("#ac").value = code; $("#ap1").focus();
};
// the kid's QR (RelayPair.qrLink): <page>#pair=<code>[&lan=<host:port>]. On the same Wi-Fi the parent picks home Wi-Fi or the
// Internet (pros and cons on each); not found within 5 s / no Wi-Fi on the kid -> straight to the Internet way.
addScreen.pick = async (code, lan) => {
  if (!auth.require(() => addScreen.pick(code, lan))) return;
  addScreen.enter();
  if (!lan || (!APP && location.protocol === "https:" && /^http:/.test(lan))) return addScreen.far(code);
  reScreen = null;
  $("#app").innerHTML = head(t("addKid"), true) + `<div class="card"><p><i class="spin"></i> ${t("pk.look")}</p></div>`;
  addScreen.bk();
  let hello = null;
  try { const r = await fetch(lanApi(lan) + "/hello", { signal: quick(5000) }); if (r.ok) hello = await r.json(); } catch {}
  if (!addScreen.on || !$("#appSetBack")) return;   // left meanwhile
  if (!hello || !hello.id) return addScreen.far(code, true);
  const k = kids.find(x => x.via === "lan" && x.id === hello.id);
  if (k) { k.target = lan; save(kids); return open(k); }
  const way = (id, icon, h, pro, con, pri) => `<div class="card"><h2>${ic(icon)} ${t(h)}</h2>
    <p>${ic("circle-check")} ${t(pro)}</p><p class="mute">${ic("minus")} ${t(con)}</p><button class="${pri ? "pri " : ""}sp" id="${id}">${t("pk.go")}</button></div>`;
  (reScreen = () => {
    $("#app").innerHTML = head(t("addKid"), true) + `<p class="mute">${ic("wifi")} ${t("pk.p")}</p>`
      + way("pkLan", "wifi", "pk.lanH", "pk.lanPro", "pk.lanCon", 1) + way("pkFar", "globe", "pk.farH", "pk.farPro", "pk.farCon");
    addScreen.bk();
    $("#pkLan").onclick = () => pairScreen(hello, lan, code);
    $("#pkFar").onclick = () => addScreen.far(code);
  })();
};
// invite link (tab-set.js "Invite another parent"): #ri=<relay origin>&rc=<id>&inv=<code>&n=<kid name>; asks only a name, no PIN
function inviteOf(h) {
  const ri = relayOf.norm(httpsOrigin(h.get("ri") || (APP ? DEFAULT_RELAY : RELAY)));
  const rc = h.get("rc") || "", inv = h.get("inv") || "";
  return ri && /^[0-9a-f]{16}$/.test(rc) && /^[0-9a-f]{32}$/.test(inv) ? { ri, rc, inv, n: (h.get("n") || "").slice(0, 40) } : null;
}
function inviteScreen(o) {
  if (!auth.require(() => inviteScreen(o))) return;
  reScreen = () => inviteScreen(o);
  let nm = ""; try { nm = localStorage.getItem("kg.pname") || ""; } catch {}
  $("#app").innerHTML = head(t("iv.h")) + `<div class="card"><h2>${ic("users")} ${esc(t("iv.h2", o.n || t("kid")))}</h2><p class="mute">${t("iv.p")}</p>
    <div class="pairf"><input id="ivN" maxlength="30" autocomplete="off" placeholder="${esc(t("jn.name"))}" aria-label="${esc(t("jn.name"))}" value="${esc(nm || KG_NAME)}"><button class="pri" id="ivGo">${ic("check")} ${t("jn.go")}</button></div><p class="err" id="ivE" role="alert"></p></div>`;
  const go = $("#ivGo"), say = m => { $("#ivE").textContent = m; };
  $("#ivN").onkeydown = e => { if (e.key === "Enter") go.click(); };
  go.onclick = async () => {
    const name = $("#ivN").value.trim(); if (!name) return say(t("jn.needName"));
    say(""); go.disabled = true;
    try {
      const r = await fetch((APP ? "/k/" + b64u(o.ri) : o.ri) + "/c/" + o.rc + "/join", { method: "POST", headers: { "Content-Type": "application/json", "X-KG-Name": KG_NAME }, body: JSON.stringify({ name, kind: APP ? "app" : "web", inv: o.inv }) });
      const j = await r.json().catch(() => ({}));
      if (!r.ok || !j.token) { say(j.error === "invite used or expired" ? t("iv.dead") : gateErr(j)); go.disabled = false; return; }
      try { localStorage.setItem("kg.pname", name); } catch {}
      const k = { id: o.rc, token: j.token, name: o.n || t("kid"), via: "relay", target: o.ri, own: 1, savedAt: Date.now() };
      kids = kids.filter(x => !(x.id === k.id && x.via === "relay")).concat(k); save(kids); if (!LOCAL) auth.syncPutNow(); reScreen = null; open(k);
    } catch { say(t("e.net")); go.disabled = false; }
  };
}
// the one parser for a relay link (typed, pasted or scanned): https + #c=<id>&k=<token>[&n=<name>]; anything else is refused
function addRelayLink(text) {
  try {
    const u = new URL(String(text).trim()), h = new URLSearchParams(u.hash.slice(1) || u.search.slice(1));
    if (u.protocol === "https:" && h.get("mv")) { const l = xfer.of(h); if (!l) return false; xfer.screen(l); return true; }
    if (u.protocol === "https:" && h.get("inv")) { const o = inviteOf(h); if (!o) return false; inviteScreen(o); return true; }
    if (u.protocol !== "https:" || !h.get("c") || !h.get("k")) return false;
    const k = { id: h.get("c"), token: h.get("k"), name: h.get("n") || t("kid"), via: "relay", target: relayOfLink(u, h) };
    kids = kids.filter(x => !(x.id === k.id && x.via === "relay")).concat(k); save(kids); open(k);
    return true;
  } catch { return false; }
}
// parent app: KGApp.scanQr() answers kgScan({text} | {st: "cancel" | "fail"}). Only our two link formats are acted on:
// a relay link (addRelayLink) or the kid phone's own QR http://<host>[:port]/#pair=<6 digits>. Never navigates anywhere.
window.kgScan = o => {
  if (o && o.st === "none") return toast("err|" + t("scan.noQr"));
  if (!o || !o.text) return;
  const raw = String(o.text).trim();
  if (/^\d{6}$/.test(raw) && anyOk()) return addScreen.far(raw);
  if (addRelayLink(raw)) return;
  try {
    const u = new URL(raw), h = new URLSearchParams(u.hash.slice(1) || u.search.slice(1)), c = h.get("pair") || "", l = h.get("lan") || "";
    if (u.protocol === "https:" && /^\d{6}$/.test(c)) return addScreen.pick(c, /^[A-Za-z0-9.-]+:\d{1,5}$/.test(l) ? "http://" + l : "");
    if (u.protocol === "http:" && /^[A-Za-z0-9.-]+$/.test(u.hostname) && /^\d{6}$/.test(c)) {
      if (!APP && location.protocol === "https:") return addScreen.far(c);
      return lanHello("http://" + u.hostname + ":" + (u.port || 8770), c);
    }
  } catch {}
  toast("err|" + t("scan.bad"));
};
// plain screens (list / add / pair): one centred column (#app.solo); render() and the overview clear it
// back: a sub-screen (app settings) shows a back arrow instead of the logo, and no settings gear
// a house button back to the parent home page when on a sub-path
const head = (title, back) => { $("#app").className = "solo"; return `<div class="row solohd">${back ? `<button type="button" class="rb" id="appSetBack" aria-label="${esc(t("back"))}" title="${esc(t("back"))}">${ic("arrow-left")}</button>` : `<span class="badge">${ic("shield")}</span>`}<h1 class="sp" style="margin:0">${title}</h1>${!back && !APP && [SITE, OLD_SITE].includes(location.origin) && location.pathname !== "/" ? `<a class="rb btn" href="/" aria-label="${esc(t("st.home"))}" title="${esc(t("st.home"))}">${ic("house")}</a>` : ""}${back ? "" : APP ? `<button type="button" class="rb" id="appSetBtn" aria-label="${esc(t("au.h"))}" title="${esc(t("au.h"))}">${ic("settings")}</button>` : `<button type="button" class="rb" data-view-set aria-label="${esc(t("vs.h"))}" title="${esc(t("vs.h"))}">${ic("settings")}</button>`}</div>`; };
document.addEventListener("click", e => { if (APP && e.target.closest && e.target.closest("#appSetBtn")) appSettings(); });
async function lanHello(target, code = "") {
  const e = $("#e1"); if (e) e.textContent = t("connecting");
  try {
    const r = await fetch(lanApi(target) + "/hello", { signal: APP ? undefined : quick(8000) });
    const hello = r.ok ? await r.json() : null;
    if (!hello || !hello.id) throw 0;
    const k = kids.find(x => x.via === "lan" && x.id === hello.id);
    if (k) { k.target = target; save(kids); return open(k); }
    pairScreen(hello, target, code);
  } catch { if ($("#e1")) $("#e1").textContent = t("add.fail", target.replace("http://", "")); else toast("err|" + t("add.failShort")); }
}

function pairScreen(hello, target, prefill = "") {
  if (!auth.require(() => pairScreen(hello, target, prefill))) return;
  const pre = target ? lanApi(target) : "/api";
  reScreen = () => pairScreen(hello, target, ($("#code") || {}).value || prefill);
  // no PIN yet (phone >= 0.9.6 says pairPin): this pairing sets it, atomically on the phone; older phones get the PIN gate after
  const newPin = hello.pairPin && !hello.pin;
  const back = APP || target || homeKids().length;   // app, or a LAN browser adding another phone, or this phone's own pairing with kids
  $("#app").innerHTML = head(back ? t("addKid") : "KidGuard", back) + `<div class="card">
    <h2>${ic("link")} ${t("pair.h")}</h2>
    ${hello.pairing ? `<p>${ic("hash")} ${t("pair.enter")}</p>
    <div class="pairf"><input id="code" inputmode="numeric" maxlength="6" placeholder="123456" value="${esc(prefill)}" aria-label="${esc(t("pair.code"))}">
    <input id="nm" placeholder="${esc(t("pair.name"))}" value="${esc(t("kid"))}" aria-label="${esc(t("pair.name"))}">
    ${hello.pin ? `<input id="pin" type="password" inputmode="numeric" maxlength="8" autocomplete="off" placeholder="${esc(t("pair.pin"))}" aria-label="${esc(t("pair.pin"))}">` : ""}
    ${newPin ? `</div><p class="mute" style="margin:10px 0 6px">${ic("key-round")} <b>${t("pair.newPin")}</b><br>${t("pair.newPinP")}</p><div class="pairf">
    <input id="np1" type="password" inputmode="numeric" maxlength="8" autocomplete="new-password" placeholder="${esc(t("pair.pin1"))}" aria-label="${esc(t("pair.pin1"))}">
    <input id="np2" type="password" inputmode="numeric" maxlength="8" autocomplete="new-password" placeholder="${esc(t("pair.pin2"))}" aria-label="${esc(t("pair.pin2"))}">` : ""}
    <button class="pri" id="go">${ic("link")} ${t("pair.go")}</button></div><p class="err" id="e"></p>`
    : `<p>${ic("hourglass")} ${t("pair.closedP")}</p><button id="retry" onclick="location.reload()">${ic("refresh-cw")} ${t("retry")}</button>`}
    ${hello.owner || hello.mode === "basic" ? "" : `<p class="mute">${ic("info")} ${t("pair.notSetup", esc((hello.miss || []).map(k => t("perm." + k)).join(", ") || t("mode.items")))}</p>`}
  </div>`;
  // app, or a LAN browser adding another phone: back to the add screen; this phone's own pairing: back to the list if it has kids
  if (back) {
    $("#appSetBack").onclick = () => APP || target ? addScreen() : appBoot(true);
    if ($("#retry") && target) $("#retry").onclick = () => lanHello(target);
  }
  const go = $("#go"); if (!go) return;
  if (prefill) (hello.pin ? $("#pin") : newPin ? $("#np1") : go).focus();
  const idle = go.innerHTML;
  // busy: the phone can take seconds (PIN hashing on old phones); show it, block double taps, give up after 20 s
  const busy = (on, label) => {
    go.disabled = on; go.setAttribute("aria-busy", on ? "true" : "false");
    go.innerHTML = on ? `<i class="spin"></i> ${label}` : idle;
    document.querySelectorAll(".pairf input").forEach(i => i.disabled = on);
  };
  go.onclick = async () => {
    if (go.disabled) return;
    $("#e").textContent = "";
    const ac = new AbortController(), to = setTimeout(() => ac.abort(), 20000);
    try {
      const body = { code: $("#code").value, pin: $("#pin") ? $("#pin").value : "" };
      // 2026-11-19 owner: left the PIN empty, saw only "not set up yet" and thought pairing was broken
      if ($("#pin") && !body.pin.trim()) { $("#pin").focus(); throw new Error(t("pe.no pin")); }
      if (newPin) {
        const a = $("#np1").value, b = $("#np2").value;
        if (!/^\d{4,8}$/.test(a)) throw new Error(t("pe.bad pin"));
        if (a !== b) throw new Error(t("pe.mismatch"));
        body.newPin = a;
      }
      // the phone keeps nothing until this page uses the token once (open -> /state): closing now leaves it unpaired
      busy(true, t("pair.busy"));
      const r = await fetch(pre + "/pair", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), signal: ac.signal });
      const j = await r.json();
      if (!r.ok) throw new Error(hasT("pe." + j.error) ? t("pe." + j.error, Math.ceil((j.wait || 60000) / 60000)) : t("pe.fail", String(j.error || r.status).slice(0, 40)));
      clearTimeout(to);
      const k = { id: j.id, token: j.token, name: $("#nm").value || t("kid"), via: "lan", ...(target ? { target } : {}), savedAt: Date.now() };
      kids = kids.filter(x => !(x.id === k.id && x.via === "lan")).concat(k); save(kids); if (!LOCAL) auth.syncPutNow();
      busy(true, t("pair.opening")); open(k);
    } catch (e) {
      clearTimeout(to); busy(false);
      $("#e").textContent = e.name === "AbortError" ? t("pe.timeout") : e.message;
    }
  };
}

// The relay's front door (owner 2026-11-11: "/" was a dead end with no phone yet): every way in from one page, as rows
// (install on the kid's phone, Device Owner QR, how to pair, the guide). Full card when no phone yet, a short one after.
function startCard(full) {
  const gUrl = id => SITE + (lang === "en" ? "/en" : "") + "/guide" + (id ? "#" + id : "");
  const row = (href, icn, k, ext) => `<a class="go" href="${href}"${ext ? ' target="_blank" rel="noopener"' : ""}><span class="gi">${ic(icn)}</span>`
    + `<span class="gtx"><b>${t("st." + k)}</b>${full ? `<small>${t("st." + k + "D")}</small>` : ""}</span>${ic(ext ? "external-link" : "chevron-right")}</a>`;
  return `<div class="card start"><h2>${ic("sparkles")} ${t(full ? "st.title" : "st.more")}</h2>${full ? `<p class="sub">${t("st.none")}</p>` : ""}`
    + row("/install", "download", "install") + row("/qr", "shield", "qr")
    + (full ? row(gUrl("pair"), "link", "pair", true) : "")
    + row(gUrl(""), "book-open", "guide", true) + `</div>`;
}

function listScreen(list) {
  if (!LOCAL && !auth.get() && !list.length) return auth.gateScreen(() => listScreen(kids.filter(k => k.via === "relay")));
  reScreen = () => listScreen(list);
  $("#app").innerHTML = head("KidGuard") + (!LOCAL ? auth.card() : "") + (list.length ? list.map((k, i) =>
    kidRow(k, i)).join("")
    : "")
    + (list.length > 1 ? `<button class="pri" id="ovGo">${ic("layout-grid")} ${t("ovN", list.length)}</button>` : "")
    + (anyOk() ? anyCard() : "") + startCard(!list.length);
  auth.wire();
  anyWire();
  kidRow.wire(list);
  kidBrief(list);
  if ($("#ovGo")) $("#ovGo").onclick = () => overview(list, () => listScreen(list));
}

// --- Parent account (cross-browser login + synced kids list) + browser QR scan ---
const auth = {
  get() { try { const a = JSON.parse(localStorage.getItem("kg.auth") || "null"); return a && a.token && a.username ? a : null; } catch { return null; } },
  set(a) { try { if (a) localStorage.setItem("kg.auth", JSON.stringify(a)); else localStorage.removeItem("kg.auth"); } catch {} if (APP) { if (a && a.username && a.token) kgCall("subSetAuth", httpsOrigin(a.url || "") || DEFAULT_RELAY, a.username, a.token); else kgCall("subSetAuth", "", "", ""); } },
  base(u) { const org = httpsOrigin(u || "") || DEFAULT_RELAY; return (APP ? "/k/" + b64u(org) : org) + "/auth"; },
  async call(path, method, body, a) {
    a = a || auth.get(); if (!a) throw errOf("unauthorized");
    const h = { "X-KG-User": a.username, "X-KG-Auth": a.token };
    if (body) h["Content-Type"] = "application/json";
    const r = await fetch(auth.base(a.url) + path, { method, headers: h, body: body ? JSON.stringify(body) : undefined, signal: quick(15000) });
    const j = await r.json().catch(() => ({}));
    if (!r.ok) throw errOf(j.error || ("HTTP " + r.status), null, j.retryAt);
    return j;
  },
  packKid(x) {
    if (!x || !x.id || !x.token) return null;
    const via = x.via === "lan" ? "lan" : "relay";
    const o = { id: String(x.id).toLowerCase(), token: String(x.token).toLowerCase(), name: String(x.name || "").slice(0, 30) || t("kid"), via, savedAt: +x.savedAt || Date.now() };
    if (x.target) o.target = String(x.target);
    if (x.own) o.own = 1;
    if (x.relay && x.relay.id && x.relay.token && x.relay.url) o.relay = { url: String(x.relay.url), id: String(x.relay.id).toLowerCase(), token: String(x.relay.token).toLowerCase(), ...(x.relay.own ? { own: 1 } : {}) };
    if (x.lan && x.lan.target && x.lan.id && x.lan.token) o.lan = { target: String(x.lan.target), id: String(x.lan.id).toLowerCase(), token: String(x.lan.token).toLowerCase(), ...(Array.isArray(x.lan.alt) && x.lan.alt.length ? { alt: x.lan.alt.slice(0, 4) } : {}) };
    if (Array.isArray(x.alt) && x.alt.length) o.alt = x.alt.slice(0, 4);
    return o;
  },
  meta() {
    const m = {};
    try { const pn = localStorage.getItem("kg.pname") || ""; if (pn) m.pname = pn.slice(0, 30); } catch {}
    if (RELAY && RELAY !== DEFAULT_RELAY) m.relay = RELAY;
    return m;
  },
  merge(srv, meta) {
    const map = new Map();
    const put = raw => {
      const x = auth.packKid(raw); if (!x) return;
      const key = x.via + ":" + x.id, prev = map.get(key);
      if (!prev) { map.set(key, x); return; }
      const newer = (+x.savedAt || 0) >= (+prev.savedAt || 0) ? x : prev;
      const older = newer === x ? prev : x;
      map.set(key, {
        ...older, ...newer,
        relay: newer.relay || older.relay,
        lan: newer.lan || older.lan,
        alt: (newer.alt && newer.alt.length ? newer.alt : older.alt) || undefined,
      });
    };
    for (const x of Array.isArray(srv) ? srv : []) put(x);
    for (const x of kids) put(x);
    kids = [...map.values()];
    if (meta && typeof meta === "object") {
      try { if (meta.pname && !localStorage.getItem("kg.pname")) localStorage.setItem("kg.pname", meta.pname); } catch {}
      if (!APP && meta.relay && httpsOrigin(meta.relay) && RELAY === DEFAULT_RELAY) setRelay(meta.relay);
    }
    save(kids, true);
    return kids;
  },
  syncPut(list, immediate) {
    const a = auth.get(); if (!a) return;
    clearTimeout(auth._t);
    const send = () => {
      const rk = (list || kids).map(x => auth.packKid(x)).filter(Boolean);
      return auth.call("/kids", "PUT", { kids: rk, meta: auth.meta() }, a).then(j => {
        if (j && j.updatedAt) { const curA = auth.get(); if (curA && curA.token === a.token) auth.set({ ...curA, updatedAt: j.updatedAt }); }
        return j;
      }).catch(e => { if (e && e.raw === "unauthorized") { auth.set(null); toast("warn|" + t("auth.expired")); } });
    };
    if (immediate) return send();
    auth._t = setTimeout(send, 300);
  },
  syncPutNow() { return auth.syncPut(kids, true); },
  async syncPull(quiet) {
    const a = auth.get(); if (!a) return false;
    try {
      const j = await auth.call("/kids", "GET", null, a);
      const before = kids.length;
      auth.merge(j.kids || [], j.meta);
      if (j.updatedAt) { const curA = auth.get(); if (curA && curA.token === a.token) auth.set({ ...curA, updatedAt: j.updatedAt }); }
      if (kids.length > (j.kids || []).length || kids.length !== before) auth.syncPut(kids, true);
      if (!quiet) toast("ok|" + t("auth.synced"));
      return true;
    } catch (e) {
      if (e && e.raw === "unauthorized") { auth.set(null); if (!quiet) toast("warn|" + t("auth.expired")); }
      return false;
    }
  },
  require(resume) {
    if (LOCAL || auth.get()) return true;
    auth.gateScreen(resume);
    return false;
  },
  gateScreen(resume, mode = "login") {
    reScreen = () => auth.gateScreen(resume, mode);
    const up = mode === "register";
    $("#app").innerHTML = head("KidGuard") + `<div class="card">
      <h2>${ic(up ? "user-plus" : "shield")} ${t("auth.pairH")}</h2>
      <p class="mute">${t("auth.pairP")}</p>
      <div class="seg" role="tablist" style="margin-bottom:12px"><button type="button" role="tab" data-gm="login" aria-selected="${!up}">${t("auth.in")}</button><button type="button" role="tab" data-gm="register" aria-selected="${up}">${t("auth.up")}</button></div>
      <div class="pairf"><input id="gaU" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="username" placeholder="${esc(t("auth.user"))}" aria-label="${esc(t("auth.user"))}">
      <input id="gaP1" type="password" autocomplete="${up ? "new-password" : "current-password"}" placeholder="${esc(t("auth.pw"))}" aria-label="${esc(t("auth.pw"))}">
      ${up ? `<input id="gaP2" type="password" autocomplete="new-password" placeholder="${esc(t("auth.pw2"))}" aria-label="${esc(t("auth.pw2"))}">` : ""}</div>
      <p class="mute" style="font-size:12px;margin:4px 0 8px">${t(up ? "auth.userH" : "auth.p")}</p>
      <details class="ownr"${!APP && RELAY !== DEFAULT_RELAY ? " open" : ""}><summary>${ic("link")} <span class="sp">${t("any.own")}</span>${ic("chevron-down")}</summary><input id="gaR" type="url" inputmode="url" autocapitalize="off" spellcheck="false" placeholder="https://kg-relay.nikhil-s-archive.workers.dev" value="${esc(RELAY !== DEFAULT_RELAY ? RELAY : "")}"></details>
      <button type="button" class="pri" id="gaGo" style="width:100%;margin-top:12px">${ic(up ? "user-plus" : "log-in")} ${t(up ? "auth.up" : "auth.in")}</button>
      <p class="err" id="gaE" role="alert"></p></div>`;
    $("#app").querySelectorAll("[data-gm]").forEach(b => b.onclick = () => auth.gateScreen(resume, b.dataset.gm));
    const go = $("#gaGo"), say = m => { const e = $("#gaE"); if (e) e.textContent = m; };
    const run = async () => {
      if (go.disabled) return;
      say("");
      const u = $("#gaU").value.trim().toLowerCase(), p1 = $("#gaP1").value, p2 = ($("#gaP2") || {}).value;
      const ownR = (($("#gaR") || {}).value || "").trim();
      if (ownR && !httpsOrigin(ownR)) return say(t("any.ownBad"));
      if (!/^[a-z0-9][a-z0-9._@-]{2,63}$/.test(u)) return say(t("auth.badUser"));
      if (p1.length < 6) return say(t("auth.badPw"));
      if (mode === "register" && p1 !== p2) return say(t("auth.mismatch"));
      const url = httpsOrigin(ownR) || RELAY || DEFAULT_RELAY;
      go.disabled = true;
      try {
        const body = { username: u, password: p1, meta: auth.meta() };
        if (mode === "register") body.kids = kids.map(x => auth.packKid(x)).filter(Boolean);
        const r = await fetch(auth.base(url) + "/" + mode, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), signal: quick(15000) });
        const j = await r.json().catch(() => ({}));
        if (!r.ok || !j.token) {
          say(j.error === "account exists" ? t("auth.exists") : j.error === "wrong credentials" ? t("auth.wrong") : gateErr({ raw: j.error, retryAt: j.retryAt, message: j.error }));
          go.disabled = false; return;
        }
        auth.set({ url, username: j.username || u, token: j.token, updatedAt: j.updatedAt || Date.now() });
        if (!APP && url !== DEFAULT_RELAY) setRelay(url);
        auth.merge(j.kids || [], j.meta);
        if (kids.length > (j.kids || []).length) await auth.syncPutNow();
        toast("ok|" + t(mode === "register" ? "auth.created" : "auth.loggedIn"));
        if (resume) resume(); else boot();
      } catch { say(t("e.net")); go.disabled = false; }
    };
    go.onclick = run;
    $("#app").querySelectorAll("input").forEach(i => i.onkeydown = e => { if (e.key === "Enter") run(); });
  },
  recHtml(a) {
    const list = kids.map(x => auth.packKid(x)).filter(Boolean);
    const when = a && a.updatedAt ? `<p class="mute" style="font-size:12px;margin:2px 0 8px">${esc(t("auth.recAt", new Date(a.updatedAt).toLocaleString()))}</p>` : "";
    const rows = list.length ? list.map(k => `<div style="border-top:1px solid var(--line);padding:8px 0;font-size:12px;word-break:break-all">
      <b>${esc(k.name)}</b> <span class="tag">${esc(k.via)}</span>
      <div><span class="mute">${esc(t("auth.recKidId"))}:</span> <code>${esc(k.id)}</code></div>
      <div><span class="mute">${esc(t("auth.recToken"))}:</span> <code>${esc(k.token)}</code></div>
      ${k.target ? `<div><span class="mute">${esc(k.via)}:</span> <code>${esc(k.target)}</code></div>` : ""}
      ${k.relay ? `<div><span class="mute">${esc(t("auth.recRelay"))}:</span> <code>${esc(k.relay.url)} · ${esc(k.relay.id)} · ${esc(k.relay.token)}</code></div>` : ""}
      ${k.lan ? `<div><span class="mute">${esc(t("auth.recLan"))}:</span> <code>${esc(k.lan.target)} · ${esc(k.lan.id)} · ${esc(k.lan.token)}</code></div>` : ""}
    </div>`).join("") : `<p class="mute" style="font-size:13px">${t("auth.recEmpty")}</p>`;
    return `<details class="ownr" style="margin:0 0 14px"><summary>${ic("key-round")} <span class="sp">${t("auth.recH")} (${list.length})</span>${ic("chevron-down")}</summary>
      <p class="mute" style="font-size:12px;margin:4px 0 6px">${t("auth.recP")}</p>${when}${rows}
      ${list.length ? `<button type="button" id="auCopyRec" style="width:100%;margin:6px 0 10px">${ic("clipboard-copy")} ${t("auth.recCopy")}</button>` : ""}</details>`;
  },
  card() {
    const a = auth.get();
    if (a) return `<div class="card row" style="gap:8px;flex-wrap:wrap"><span class="sp" style="min-width:0">${ic("user")} <b>${esc(t("auth.as", a.username))}</b></span><button type="button" class="sm" id="authSync">${ic("refresh-cw")} ${t("auth.sync")}</button><button type="button" class="sm" id="authAcc">${ic("settings")} ${t("auth.h")}</button></div>`;
    return `<div class="card"><h2>${ic("user")} ${t("auth.h")}</h2><p class="mute">${t("auth.p")}</p><div class="row" style="gap:8px;flex-wrap:wrap"><button type="button" class="pri" id="authIn">${ic("log-in")} ${t("auth.in")}</button><button type="button" id="authUp">${ic("user-plus")} ${t("auth.up")}</button></div></div>`;
  },
  wire() {
    if ($("#authIn")) $("#authIn").onclick = () => auth.modal("login");
    if ($("#authUp")) $("#authUp").onclick = () => auth.modal("register");
    if ($("#authAcc")) $("#authAcc").onclick = () => auth.modal("account");
    if ($("#authSync")) $("#authSync").onclick = async () => { if (await auth.syncPull(false)) reScreen ? reScreen() : boot(); };
  },
  modal(mode) {
    const a = auth.get();
    mode = mode || (a ? "account" : "login");
    const form = m => {
      if (m === "account" && a) return `<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("user", esc(a.username))}
        <div class="row" style="gap:8px;margin-bottom:14px"><button type="button" class="sp" id="auSync">${ic("refresh-cw")} ${t("auth.sync")}</button><button type="button" class="bad sp" id="auOut">${ic("log-out")} ${t("auth.out")}</button></div>
        ${auth.recHtml(a)}
        <label class="row" style="gap:8px;margin-bottom:14px;cursor:pointer"><input type="checkbox" id="auClr"><span>${t("auth.clearKids")}</span></label>
        <hr style="margin:12px 0;border:0;border-top:1px solid var(--line)">
        <p style="margin:0 0 8px"><b>${t("auth.chgPw")}</b></p>
        <div class="pairf"><input id="auOld" type="password" autocomplete="current-password" placeholder="${esc(t("auth.oldPw"))}">
        <input id="auNew1" type="password" autocomplete="new-password" placeholder="${esc(t("auth.newPw"))}">
        <input id="auNew2" type="password" autocomplete="new-password" placeholder="${esc(t("auth.pw2"))}"></div>
        <button type="button" class="pri" id="auPwGo" style="width:100%;margin-top:8px">${ic("key-round")} ${t("auth.chgPw")}</button><p class="err" id="auE"></p></div>`;
      const up = m === "register";
      return `<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead(up ? "user-plus" : "log-in", t(up ? "auth.up" : "auth.in"))}
        <div class="seg" role="tablist" style="margin-bottom:12px"><button type="button" role="tab" data-am="login" aria-selected="${!up}">${t("auth.in")}</button><button type="button" role="tab" data-am="register" aria-selected="${up}">${t("auth.up")}</button></div>
        <div class="pairf"><input id="auU" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="username" placeholder="${esc(t("auth.user"))}" aria-label="${esc(t("auth.user"))}">
        <input id="auP1" type="password" autocomplete="${up ? "new-password" : "current-password"}" placeholder="${esc(t("auth.pw"))}" aria-label="${esc(t("auth.pw"))}">
        ${up ? `<input id="auP2" type="password" autocomplete="new-password" placeholder="${esc(t("auth.pw2"))}" aria-label="${esc(t("auth.pw2"))}">` : ""}</div>
        <p class="mute" style="font-size:12px;margin:4px 0 8px">${t(up ? "auth.userH" : "auth.p")}</p>
        <details class="ownr"${!APP && RELAY !== DEFAULT_RELAY ? " open" : ""}><summary>${ic("link")} <span class="sp">${t("any.own")}</span>${ic("chevron-down")}</summary><input id="auR" type="url" inputmode="url" autocapitalize="off" spellcheck="false" placeholder="https://kg-relay.nikhil-s-archive.workers.dev" value="${esc(RELAY !== DEFAULT_RELAY ? RELAY : "")}"></details>
        <button type="button" class="pri" id="auGo" style="width:100%;margin-top:12px">${ic(up ? "user-plus" : "log-in")} ${t(up ? "auth.up" : "auth.in")}</button><p class="err" id="auE"></p></div>`;
    };
    sheet(form(mode), (pop, done) => {
      const say = m => { const e = pop.querySelector("#auE"); if (e) e.textContent = m; };
      pop.querySelectorAll("[data-am]").forEach(b => b.onclick = () => { done(); auth.modal(b.dataset.am); });
      if (pop.querySelector("#auSync")) pop.querySelector("#auSync").onclick = async () => { if (await auth.syncPull(false)) { done(); cur ? render() : reScreen ? reScreen() : boot(); } };
      if (pop.querySelector("#auCopyRec")) pop.querySelector("#auCopyRec").onclick = () => {
        const dump = JSON.stringify({ username: a.username, exportedAt: Date.now(), meta: auth.meta(), kids: kids.map(x => auth.packKid(x)).filter(Boolean) }, null, 2);
        navigator.clipboard?.writeText(dump).then(() => toast("ok|" + t("auth.recCopied")), () => toast("warn|" + t("copyFail")));
      };
      if (pop.querySelector("#auOut")) pop.querySelector("#auOut").onclick = async () => {
        const clr = !!(pop.querySelector("#auClr") || {}).checked;
        await auth.call("/logout", "POST", {}, a).catch(() => {});
        auth.set(null);
        if (clr) { kids = kids.filter(x => x.via !== "relay"); save(kids, true); if (cur && cur.via === "relay") { gen++; clearInterval(timer); cur = null; } }
        done(); toast("ok|" + t("auth.loggedOut")); boot();
      };
      if (pop.querySelector("#auPwGo")) pop.querySelector("#auPwGo").onclick = async () => {
        say("");
        const o = pop.querySelector("#auOld").value, n1 = pop.querySelector("#auNew1").value, n2 = pop.querySelector("#auNew2").value;
        if (n1.length < 6) return say(t("auth.badPw"));
        if (n1 !== n2) return say(t("auth.mismatch"));
        try { await auth.call("/password", "POST", { oldPassword: o, newPassword: n1 }, a); done(); toast("ok|" + t("auth.pwDone")); }
        catch (e) { say(e.raw === "wrong credentials" ? t("auth.wrong") : gateErr(e)); }
      };
      const go = pop.querySelector("#auGo");
      if (go) {
        const run = async () => {
          say("");
          const u = pop.querySelector("#auU").value.trim().toLowerCase(), p1 = pop.querySelector("#auP1").value, p2 = (pop.querySelector("#auP2") || {}).value;
          const ownR = ((pop.querySelector("#auR") || {}).value || "").trim();
          if (ownR && !httpsOrigin(ownR)) return say(t("any.ownBad"));
          if (!/^[a-z0-9][a-z0-9._@-]{2,63}$/.test(u)) return say(t("auth.badUser"));
          if (p1.length < 6) return say(t("auth.badPw"));
          if (mode === "register" && p1 !== p2) return say(t("auth.mismatch"));
          const url = httpsOrigin(ownR) || RELAY || DEFAULT_RELAY;
          go.disabled = true;
          try {
            const body = { username: u, password: p1, meta: auth.meta() };
            if (mode === "register") body.kids = kids.map(x => auth.packKid(x)).filter(Boolean);
            const r = await fetch(auth.base(url) + "/" + mode, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), signal: quick(15000) });
            const j = await r.json().catch(() => ({}));
            if (!r.ok || !j.token) {
              say(j.error === "account exists" ? t("auth.exists") : j.error === "wrong credentials" ? t("auth.wrong") : gateErr({ raw: j.error, retryAt: j.retryAt, message: j.error }));
              go.disabled = false; return;
            }
            auth.set({ url, username: j.username || u, token: j.token, updatedAt: j.updatedAt || Date.now() });
            if (!APP && url !== DEFAULT_RELAY) setRelay(url);
            auth.merge(j.kids || [], j.meta);
            if (kids.length > (j.kids || []).length) await auth.syncPutNow();
            done(); toast("ok|" + t(mode === "register" ? "auth.created" : "auth.loggedIn"));
            boot();
          } catch { say(t("e.net")); go.disabled = false; }
        };
        go.onclick = run;
        pop.querySelectorAll("input").forEach(i => i.onkeydown = e => { if (e.key === "Enter") run(); });
      }
    });
  },
  async scanFile(file) {
    if (!file) return;
    if (!("BarcodeDetector" in window)) return toast("err|" + t("scan.noBrowser"));
    try {
      const bm = await createImageBitmap(file);
      const res = await new BarcodeDetector({ formats: ["qr_code"] }).detect(bm);
      if (bm.close) bm.close();
      if (!res.length || !res[0].rawValue) return toast("err|" + t("scan.noQr"));
      window.kgScan({ text: res[0].rawValue });
    } catch { toast("err|" + t("scan.bad")); }
  },
  async scanCam() {
    if (!("BarcodeDetector" in window) || !navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) return toast("err|" + t("scan.noBrowser"));
    let stream = null, stop = false;
    try { stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: "environment" } }); }
    catch { return toast("err|" + t("scan.camErr")); }
    const bd = new BarcodeDetector({ formats: ["qr_code"] });
    sheet(`<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("scan-line", t("scan.cam"))}<video id="scV" playsinline autoplay muted style="width:100%;border-radius:12px;background:#000;max-height:55vh"></video></div>`, (pop, done) => {
      const v = pop.querySelector("#scV"); v.srcObject = stream;
      const cleanup = () => { stop = true; stream.getTracks().forEach(tr => tr.stop()); };
      const tick = async () => {
        if (stop || !v.isConnected) return cleanup();
        if (v.readyState >= 2) try {
          const r = await bd.detect(v);
          if (r.length && r[0].rawValue) { cleanup(); done(); window.kgScan({ text: r[0].rawValue }); return; }
        } catch {}
        setTimeout(tick, 250);
      };
      setTimeout(tick, 300);
    }).then(() => { stop = true; stream.getTracks().forEach(tr => tr.stop()); });
  },
};
