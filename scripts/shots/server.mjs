// Fake child phone for screenshots: serves ui/ like Api.kt does and answers the page's API from fixtures/*.json.
// Node 20, no deps. Usage: node server.mjs [--lang vi|en] [--now <epoch ms>] [--kids bin:8771,mia:8772,tom:8773]
// Every port answers as one kid (the first port is also the page's own origin). Sample data only: invented kids,
// a generic central-Hanoi map area, no real person or address.
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const UI = path.resolve(HERE, "../../ui");
const FIX = path.join(HERE, "fixtures");
const arg = (n, d) => { const i = process.argv.indexOf("--" + n); return i > 0 ? process.argv[i + 1] : d; };
const LANG = arg("lang", "vi");
// --patch file.json: fields merged over every /state (e.g. {"mode":"basic","owner":false} to see basic mode)
const PATCH = arg("patch") ? JSON.parse(fs.readFileSync(arg("patch"), "utf8")) : {};
// the fixtures' phone runs the current app (else NEED in kid.js marks every newer feature "update the kid's phone");
// --patch '{"version":"0.9.28"}' shows that state
const KG_VERSION = (fs.readFileSync(new URL("../../android/gradle.properties", import.meta.url), "utf8").match(/^kg\.version=(.+)$/m) || [])[1];
const KIDS = arg("kids", "bin:8771").split(",").map(s => s.split(":")).map(([k, p]) => [k, +p]);

// "now" of the story: today 16:20 local unless --now is given (the page clock is shifted to the same instant by shoot.mjs)
const NOW = +arg("now", 0) || (() => { const d = new Date(); d.setHours(16, 20, 0, 0); return d.getTime(); })();
const midnight = new Date(NOW); midnight.setHours(0, 0, 0, 0);
const dkey = ms => { const d = new Date(ms); return d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0"); };
const U = { s: 1e3, m: 6e4, h: 36e5, d: 864e5 };

// "@0" / "@-5m" / "@-2d" = NOW + offset; "@07:30" = today at that time; "@day:-1" = date key; {vi,en} = text in --lang
function resolve(v) {
  if (Array.isArray(v)) return v.map(resolve);
  if (v && typeof v === "object") {
    if (typeof v.vi === "string" && typeof v.en === "string" && Object.keys(v).length === 2) return v[LANG];
    return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, resolve(x)]));
  }
  if (typeof v !== "string" || v[0] !== "@") return v;
  let m;
  if ((m = /^@day:(-?\d+)$/.exec(v))) return dkey(NOW + m[1] * U.d);
  if ((m = /^@(\d\d):(\d\d)$/.exec(v))) return midnight.getTime() + m[1] * U.h + m[2] * U.m;
  if ((m = /^@(-?\d+)([smhd])?$/.exec(v))) return NOW + m[1] * (U[m[2]] || 0);
  return v;
}
const merge = (a, b) => {
  if (!b || typeof b !== "object" || Array.isArray(b)) return b;
  const o = { ...a };
  for (const [k, v] of Object.entries(b)) o[k] = v && typeof v === "object" && !Array.isArray(v) && a && typeof a[k] === "object" && !Array.isArray(a[k]) && !("vi" in v) ? merge(a[k], v) : v;
  return o;
};
const readFix = n => JSON.parse(fs.readFileSync(path.join(FIX, n + ".json"), "utf8"));
function kidFixture(name) {
  let j = readFix(name);
  if (j.$extends) { const { $extends, ...rest } = j; j = merge(readFix($extends), rest); }
  return j;
}

// the phone keeps its rules in memory so edits made while shooting (none by default) behave
const rulesOf = {};
function stateOf(name) {
  const f = resolve(kidFixture(name));
  if (rulesOf[name]) f.rules = rulesOf[name];
  f.t = NOW - 18e3;
  if (name === "bin") f.track = trackOf().filter(p => p[0] >= midnight.getTime() - U.d);
  if (name === "bin") f.batLog = batLogOf(f.battery, f.charging);
  if (name === "bin" && !f.timetable) f.timetable = ttOf();
  return f;
}
// Kid Home timetable (TimetableLogic.forParent): Mon-Fri mornings, two afternoons, default bells
function ttOf() {
  const g = (t0, n) => Array.from({ length: n }, (_, i) => { const s = t0 + i * 50 + (i >= 2 ? 15 : 0); return [s, s + 45]; });
  const A = ["Toán", "Tiếng Việt", "Anh", "Khoa học", "Đạo đức"], B = ["Tiếng Việt", "Toán", "Thể dục", "", "Âm nhạc"];
  const days = {}; for (let d = 1; d <= 5; d++) days[d] = { am: (d % 2 ? A : B).slice(0, d === 3 ? 4 : 5), pm: d === 2 || d === 4 ? ["Mĩ thuật", "Tin học"] : [] };
  return { days, bells: { am: g(420, 5), pm: g(810, 3) } };
}
// battery since yesterday 0:00 (BatLog.kt points [t, pct, charging]): charged overnight, drained by day, a top-up in the
// evening, off 1:00-3:00 (a gap in the line), unplugged at 7:00 and draining to the fixture's level now
function batLogOf(now, chg) {
  const y = midnight.getTime() - U.d, out = [], at = (h, p, c) => out.push([Math.round(y + h * 36e5), p, c]);
  for (let h = 0; h < 7; h += 0.5) at(h, 100, 1);
  for (let p = 99; p >= 22; p--) at(7 + (99 - p) * 13.5 / 77, p, 0);
  for (let p = 23; p <= 100; p++) at(20.5 + (p - 23) * 3.5 / 77, p, 1);
  at(25, 100, 1); at(27, 100, 1); for (let h = 27.5; h < 31; h += 0.5) at(h, 100, 1);
  const end = (NOW - y) / 36e5;
  for (let p = 99; p >= now; p--) at(31 + (99 - p) * (end - 31.2) / Math.max(1, 99 - now), p, chg ? 1 : 0);
  return out;
}

// today's walk: waypoints (minutes since midnight) + a few metres of jitter, deterministic
function trackOf() {
  const pts = readFix("track").points;
  let seed = 7; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647 - 0.5;
  const out = pts.map(([min, lat, lng]) => [midnight.getTime() + min * U.m, +(lat + rnd() * 0.00006).toFixed(5), +(lng + rnd() * 0.00006).toFixed(5), 12 + Math.round(Math.abs(rnd()) * 20)]);
  // one GPS spike (2 km off for 30 s, kid 0.9.95 page draws it as an odd point) and GPS speed on a few moving points
  const i = Math.floor(out.length / 3), a = out[i];
  if (a && out[i + 1]) out.splice(i + 1, 0, [a[0] + 30000, +(a[1] + 0.018).toFixed(5), a[2], 56]);
  out.forEach((p, j) => { if (j % 4 === 1 && p[3] < 30) p.push(18 + j % 9); });
  return out;
}

// ---- generated pictures --------------------------------------------------------------
const BRAND = {
  "com.roblox.client": ["#e2231a", "R"], "com.google.android.youtube": ["#ff0000", "▶"], "com.mojang.minecraftpe": ["#5b8731", "M"],
  "com.zhiliaoapp.musically": ["#111111", "♪"], "com.zing.zalo": ["#0068ff", "Z"], "com.android.chrome": ["#4285f4", "C"],
  "com.duolingo": ["#58cc02", "D"], "org.khanacademy.android": ["#14bf96", "K"], "com.supercell.clashroyale": ["#2b6cb0", "C"],
  "com.google.android.apps.photos": ["#ea4335", "P"], "com.google.android.apps.maps": ["#34a853", "M"], "com.spotify.music": ["#1db954", "S"],
  "com.google.android.calculator": ["#5f6368", "="], "com.google.android.apps.classroom": ["#0f9d58", "G"], "com.facebook.orca": ["#0084ff", "m"],
  "com.google.android.apps.docs": ["#1a73e8", "D"], "com.instagram.android": ["#c13584", "I"], "dev.kidguard": ["#2563eb", "K"],
};
function iconSvg(pkg, size = 96) {
  const [c, g] = BRAND[pkg] || ["#64748b", (pkg.split(".").pop() || "?")[0].toUpperCase()];
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 96 96"><rect width="96" height="96" rx="22" fill="${c}"/>` +
    `<text x="48" y="64" text-anchor="middle" font-family="Helvetica,Arial,sans-serif" font-weight="700" font-size="52" fill="#fff">${g}</text></svg>`;
}
// what the "Screen" tab mirrors: the kid's home screen (a launcher with a few apps), 360x760
function screenSvg() {
  const apps = ["com.zing.zalo", "com.android.chrome", "com.duolingo", "org.khanacademy.android", "com.google.android.apps.classroom", "com.google.android.apps.photos",
    "com.google.android.apps.maps", "com.google.android.calculator", "com.spotify.music", "com.mojang.minecraftpe", "com.roblox.client", "com.google.android.youtube"];
  const names = ["Zalo", "Chrome", "Duolingo", "Khan Academy", "Classroom", "Photos", "Maps", "Calculator", "Spotify", "Minecraft", "Roblox", "YouTube"];
  let cells = "";
  apps.forEach((p, i) => {
    const x = 28 + (i % 4) * 82, y = 218 + Math.floor(i / 4) * 100, c = BRAND[p][0];
    cells += `<rect x="${x}" y="${y}" width="56" height="56" rx="14" fill="${c}"/><text x="${x + 28}" y="${y + 38}" text-anchor="middle" font-size="30" font-weight="700" fill="#fff" font-family="Helvetica,Arial,sans-serif">${BRAND[p][1]}</text>` +
      `<text x="${x + 28}" y="${y + 76}" text-anchor="middle" font-size="11" fill="#fff" font-family="Helvetica,Arial,sans-serif">${names[i]}</text>`;
  });
  const d = new Date(NOW), hh = String(d.getHours()).padStart(2, "0") + ":" + String(d.getMinutes()).padStart(2, "0");
  const dock = ["com.zing.zalo", "com.android.chrome", "com.google.android.apps.photos", "com.duolingo"].map((p, i) =>
    `<rect x="${32 + i * 78}" y="560" width="52" height="52" rx="14" fill="${BRAND[p][0]}"/><text x="${58 + i * 78}" y="594" text-anchor="middle" font-size="28" font-weight="700" fill="#fff" font-family="Helvetica,Arial,sans-serif">${BRAND[p][1]}</text>`).join("");
  return `<svg xmlns="http://www.w3.org/2000/svg" width="360" height="657" viewBox="0 0 360 657"><defs><linearGradient id="w" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#1e3a8a"/><stop offset=".55" stop-color="#6d28d9"/><stop offset="1" stop-color="#db2777"/></linearGradient></defs>
<rect width="360" height="657" fill="url(#w)"/><text x="18" y="24" font-size="13" fill="#fff" font-family="Helvetica,Arial,sans-serif" font-weight="600">${hh}</text><text x="342" y="24" text-anchor="end" font-size="13" fill="#fff" font-family="Helvetica,Arial,sans-serif">77%</text>
<text x="180" y="112" text-anchor="middle" font-size="64" fill="#fff" font-weight="300" font-family="Helvetica,Arial,sans-serif">${hh}</text>
<text x="180" y="146" text-anchor="middle" font-size="16" fill="#e2e8f0" font-family="Helvetica,Arial,sans-serif">${d.toLocaleDateString(LANG === "vi" ? "vi-VN" : "en-US", { weekday: "long", day: "numeric", month: "long" })}</text>
<rect x="30" y="164" width="300" height="34" rx="17" fill="#ffffff33"/><text x="180" y="186" text-anchor="middle" font-size="13" fill="#fff" font-family="Helvetica,Arial,sans-serif">${LANG === "vi" ? "Còn 45 phút hôm nay" : "45 min left today"}</text>
${cells}<rect x="14" y="548" width="332" height="76" rx="26" fill="#ffffff33"/>${dock}</svg>`;
}

// ---- http ------------------------------------------------------------------------------
const TYPES = { ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8" };
let FAULT = "ok";
function serve(name) {
  return http.createServer((req, res) => {
    const u = new URL(req.url, "http://x"), p = u.pathname;
    const cors = { "Access-Control-Allow-Origin": req.headers.origin || "*", "Access-Control-Allow-Headers": "X-KG-Token, X-KG-Name, Content-Type", "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE",
      "Access-Control-Allow-Private-Network": "true", "Access-Control-Expose-Headers": "X-KG-Seq, X-KG-Age, X-KG-Err", "Cache-Control": "no-store", Vary: "Origin" };
    const send = (code, type, body) => { res.writeHead(code, { "Content-Type": type, ...cors }); res.end(body); };
    const json = (o, code = 200) => send(code, "application/json; charset=utf-8", JSON.stringify(o));
    if (req.method === "OPTIONS") { res.writeHead(204, cors); return res.end(); }
    let body = []; req.on("data", c => body.push(c));
    req.on("end", () => {
      const text = Buffer.concat(body).toString();
      if (p === "/" || p === "/index.html") return send(200, "text/html; charset=utf-8", fs.readFileSync(path.join(UI, "index.html")));
      let m = /^\/(?:ui|assets)\/([a-z0-9][a-z0-9-]*)\.(js|css)$/.exec(p);
      if (m) { const f = path.join(UI, "assets", m[1] + "." + m[2]); return fs.existsSync(f) ? send(200, TYPES["." + m[2]], fs.readFileSync(f)) : send(404, "text/plain", "not found"); }
      // test switch (shoot.mjs --faults): ok | down (connection dropped) | e500 (phone error) | slow (15 s, then ok)
      if (p === "/__fault") { FAULT = u.searchParams.get("m") || "ok"; return send(200, "text/plain", FAULT); }
      if (!p.startsWith("/api/")) return send(404, "text/plain", "not found");
      if (FAULT === "down") return req.socket.destroy();
      if (FAULT === "e500" && p !== "/api/icon") return json({ error: "boom" }, 500);
      if (FAULT === "slow" && !req.__late) { req.__late = 1; return setTimeout(() => req.emit("end"), 15000); }
      const a = p.slice(4);
      const st = () => { const s = stateOf(name), r = s.rules; if (KG_VERSION) s.version = KG_VERSION; Object.assign(s, resolve(PATCH)); if (PATCH.rules && r) s.rules = Object.assign(r, PATCH.rules); return s; };   // "rules" merged one level deep
      if (a === "/hello") return json({ id: st().id, pairing: false, pin: true, pairPin: true, owner: true, mode: "owner" });
      if (a === "/state") return json(st());
      if (a === "/rules" && req.method === "PUT") { try { const r = JSON.parse(text); delete r.pin; r.pinSet = true; r.rev = Date.now(); rulesOf[name] = r; return json(r); } catch { return json({ error: "bad json" }, 400); } }
      if (a === "/cmd") return json({ result: "ok" });
      if (a === "/live") return json({ result: "ok" });
      if (a === "/logday") {   // one day of Nhật ký + app sessions (`use`): today 07:30 -> 16:20, the state's apps in turn
        const s = st(), day = u.searchParams.get("day") || "", apps = (s.apps || []).filter(x => x.ms > 0).slice(0, 6).map(x => x.pkg);
        const ses = []; for (let i = 0, t = 27000; t < 58800 && apps.length; i++) { const d = 60 + (i * 397) % 1500; ses.push([i % apps.length, t, t + d]); t += d + 120 + (i * 211) % 900; }
        const y0 = new Date(Date.now() - 864e5).setHours(0, 0, 0, 0), d0 = new Date(day + "T00:00").getTime();   // bat: yesterday's curve moved to that day
        const bat = batLogOf(40, false).filter(q => q[0] >= y0 && q[0] < y0 + 864e5).map(q => [q[0] - y0 + d0, q[1], q[2]]);
        return json({ day, bat, days: { [day]: (s.events || []).length + (s.log || []).length }, cut: false, ev: (s.events || []).slice().reverse(), lg: (s.log || []).slice().reverse(), use: { p: apps, s: ses } });
      }
      if (a === "/stats") {   // kid >= 0.9.85: per-day stats, made up from the date (every 9th day has no data)
        if (name !== "bin") return json({ error: "nf" }, 404);
        const days = [], pk = (st().apps || []).map(x => x.pkg).slice(0, 6);
        for (let d = new Date(u.searchParams.get("from") + "T12:00:00"); d <= new Date(u.searchParams.get("to") + "T12:00:00") && d.getTime() < NOW; d.setDate(d.getDate() + 1)) {
          const i = Math.round(d.getTime() / U.d), wk = (d.getDay() + 6) % 7 >= 5; if (i % 9 === 0) continue;
          const h = Array.from({ length: 24 }, (_, x) => x < 7 ? 0 : x === 7 ? 12 : x < 14 ? (wk ? 18 : 3) + (i * x) % 7 : x < 17 ? 8 + (i + x) % 9 : x < 20 ? 14 + (i * x) % 11 : x < 22 ? 12 + (i % 5) * 4 : x === 22 ? (i % 3 ? 6 : 0) + (i % 4) * 3 : 0);
          const ms = h.reduce((a, b) => a + b, 0) * 6e4, apps = {}; pk.forEach((p, j) => { apps[p] = Math.round(ms / [2.2, 4, 6, 9, 14, 30][j]); });
          days.push({ d: d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0"), ms, apps, h, first: 420 + (i % 5) * 12, unl: 30 + (i * 7) % 40, last: 1230 + (i % 6) * 10, blk: i % 4 === 0 ? 0 : (i * 7) % 9, req: i % 3, reqOk: i % 3 === 2 ? 1 : 0, bat: { chg: 60 + (i % 5) * 20, low: i % 7 === 0 ? 1 : 0, min: 9 + (i % 6) * 4 } });
        }
        return json({ days });
      }
      if (a === "/track" && u.searchParams.get("from")) {   // range (kid >= 0.9.83): today's walk copied back day by day, every 6th day empty, small shifts
        const f = +u.searchParams.get("from"), to = +u.searchParams.get("to"), out = [];
        for (let i = 0; i < 70; i++) { if (i % 6 === 5) continue; const sh = -i * U.d, j = i % 4 * 0.0004; for (const p of trackOf()) { const t = p[0] + sh + (i % 3) * 20 * U.m; if (name === "bin" && t >= f && t < to) out.push([t, +(p[1] + (i % 5 ? 0 : j)).toFixed(5), p[2], p[3]]); } }
        return json({ track: out.sort((x, y) => x[0] - y[0]) });
      }
      if (a === "/track") return json({ track: name === "bin" ? trackOf() : [] });
      if (a === "/device") return json(resolve(readFix("device")));
      if (a === "/files") return json(resolve(readFix("files")));
      if (a === "/icon") return send(200, "image/svg+xml", iconSvg(u.searchParams.get("pkg") || ""));
      if (a === "/screen") return send(200, "image/svg+xml", screenSvg());
      if (a === "/input") return json({ result: "ok" });
      return json({ error: "not found" }, 404);
    });
  });
}

if (import.meta.url === `file://${process.argv[1]}`) {
  for (const [name, port] of KIDS) serve(name).listen(port, "127.0.0.1", () => console.log(`kid ${name}: http://127.0.0.1:${port}/  (${LANG})`));
}
export { serve, NOW };
