// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// --- location history map (no external scripts: OSM tiles as <img> + SVG overlay) -----------
let trk = [], trkLoaded = 0, trkDay = "", mv = null;
// --- shared date picker: one button + one month popover (lives outside #app, so re-renders keep it open) -----------
const dpCfg = {};   // id -> { sel: "YYYY-MM-DD", days: Set|array of selectable days, onPick(day) }
let dpOpen = null, dpM = null;
function dayLabel(k) { const td = dkey(Date.now()); return k === td ? t("today") : k === dkey(Date.now() - 864e5) ? t("yesterday") : k ? dm(k) : t("pickDay"); }
// Shared day picker (the only one on the page: Lịch sử, Vị trí, Hôm nay chart, Nhật ký). cfg:
//   sel "YYYY-MM-DD"; onPick(day); days: array of pickable days, OR min/max: every day in that range is pickable;
//   counts {day: n}: a small number under each day; labels {day: "text"}: a small text under each day (km on Vị trí); nav: true adds ‹ › buttons that step to the previous / next pickable day.
//   metrics [{id, icon, lbl: i18n key, v: {day: number}, cell(n) -> short text, tot(n) -> text, note?: one grey line}]: per-day values instead of labels;
//   the month's total shows under the title, and with 2+ metrics a switch picks which one (kept per picker id in dayBtn.m).
//   (owner 2026-12-08 "nút chuyển kiểu xem: quãng đường / thời gian, tổng dưới tháng; reuse ở màn khác")
const dpOk = (c, k) => c.days.has(k) || !!(c.min && k >= c.min && k <= c.max);
function dpStep(c, n) {
  if (c.min) { const d = c.sel || c.max, x = dkey(new Date(+d.slice(0, 4), +d.slice(5, 7) - 1, +d.slice(8, 10) + n, 12).getTime()); return dpOk(c, x) ? x : null; }
  const a = [...c.days].sort(), i = a.indexOf(c.sel); return i < 0 ? null : a[i + n] || null;
}
function dayBtn(id, cfg) {
  const c = dpCfg[id] = { ...cfg, days: new Set(cfg.days || []) };
  const btn = `<button type="button" class="dpb${c.nav ? " sp" : ""}" data-dp="${id}" aria-haspopup="dialog">${ic("calendar")} ${esc(dayLabel(c.sel))}</button>`;
  if (!c.nav) return btn;
  const st = (n, icn, lbl) => `<button type="button" class="sm" data-dps="${id}|${n}" aria-label="${esc(t(lbl))}" ${dpStep(c, n) ? "" : "disabled"}>${ic(icn)}</button>`;
  return `<div class="row nw dpnav">${st(-1, "chevron-left", "dp.prev")}${btn}${st(1, "chevron-right", "dp.next")}</div>`;
}
dayBtn.m = {};   // picker id -> chosen metric id
function dpBind(root) {
  root.querySelectorAll("[data-dps]").forEach(b => b.onclick = () => { const [id, n] = b.dataset.dps.split("|"), c = dpCfg[id], k = c && dpStep(c, +n); if (k) c.onPick(k); });
  root.querySelectorAll("[data-dp]").forEach(b => b.onclick = () => { dpOpen = b.dataset.dp; const c = dpCfg[dpOpen], d = c.sel || dkey(Date.now()); dpM = { y: +d.slice(0, 4), m: +d.slice(5, 7) - 1 }; dpDraw(); });
  if (dpOpen) dpDraw();   // a re-render must not lose the open popover (data may have changed)
}
function dpClose() { dpOpen = null; $("#dpPop").style.display = "none"; }
function dpDraw() {
  const pop = $("#dpPop"), c = dpOpen && dpCfg[dpOpen];
  if (!c || !document.querySelector(`[data-dp="${dpOpen}"]`)) return dpClose();
  const p2 = x => String(x).padStart(2, "0"), today = dkey(Date.now());
  const off = (new Date(dpM.y, dpM.m, 1).getDay() + 6) % 7, n = new Date(dpM.y, dpM.m + 1, 0).getDate(), cells = Array(off).fill("<span></span>");
  const ms = c.metrics || [], M = ms.find(x => x.id === dayBtn.m[dpOpen]) || ms[0];
  let sum = 0;
  for (let d = 1; d <= n; d++) { const k = `${dpM.y}-${p2(dpM.m + 1)}-${p2(d)}`;
    const mv = M ? +M.v[k] || 0 : 0; sum += mv;
    const lb = M ? (mv > 0 ? M.cell(mv) : "") : c.labels && c.labels[k] || "";
    const n = c.counts ? +c.counts[k] || 0 : -1, cnt = n >= 0 ? `<small class="dpn${n ? "" : " mute"}">${n || "·"}</small>` : lb ? `<small class="dpn">${esc(lb)}</small>` : "";
    cells.push(dpOk(c, k) ? `<button type="button" class="${n === 0 ? "" : "pri"}${k === c.sel ? " sel" : ""}" data-k="${k}" aria-label="${esc(new Date(dpM.y, dpM.m, d).toLocaleDateString(lang, { dateStyle: "long" }) + (n >= 0 ? " · " + n : lb ? " · " + lb : ""))}">${d}${cnt}</button>` : `<span class="mute" aria-disabled="true">${d}</span>`); }
  const mt = new Date(dpM.y, dpM.m, 1).toLocaleDateString(lang, { month: "long", year: "numeric" });
  pop.innerHTML = `<div class="dp"><div class="row"><button id="dpP" aria-label="${esc(t("dp.prev"))}">${ic("chevron-left")}</button><b class="sp" style="text-align:center">${esc(mt.charAt(0).toUpperCase() + mt.slice(1))}</b><button id="dpN" aria-label="${esc(t("dp.next"))}">${ic("chevron-right")}</button></div>
    ${M ? `<div class="mute" style="text-align:center;margin-top:2px">${esc(t("dp.tot"))}: <b>${sum > 0 ? esc(M.tot(sum)) : "—"}</b></div>` : ""}${M && M.note ? `<div class="mute" style="text-align:center;font-size:13px">${ic("info")} ${esc(M.note)}</div>` : ""}
    ${ms.length > 1 ? `<div class="seg" role="tablist" style="margin:10px 0 0">${ms.map(x => `<button type="button" role="tab" data-dpm="${esc(x.id)}" aria-selected="${x === M}">${ic(x.icon)} ${esc(t(x.lbl))}</button>`).join("")}</div>` : ""}
    <div class="dpg">${t("wd").map(x => `<span class="mute">${x}</span>`).join("")}${cells.join("")}</div>
    <div class="row" style="margin-top:10px"><button id="dpT" class="sp">${ic("calendar")} ${t("today")}</button><button id="dpX">${ic("x")} ${t("close")}</button></div></div>`;
  pop.style.display = "flex";
  $("#dpP").onclick = () => { dpM = dpM.m ? { y: dpM.y, m: dpM.m - 1 } : { y: dpM.y - 1, m: 11 }; dpDraw(); };
  $("#dpN").onclick = () => { dpM = dpM.m < 11 ? { y: dpM.y, m: dpM.m + 1 } : { y: dpM.y + 1, m: 0 }; dpDraw(); };
  $("#dpT").onclick = () => { if (dpOk(c, today)) { const f = c.onPick; dpClose(); f(today); } else { dpM = { y: +today.slice(0, 4), m: +today.slice(5, 7) - 1 }; dpDraw(); } };
  $("#dpX").onclick = dpClose;
  pop.querySelectorAll("[data-dpm]").forEach(b => b.onclick = () => { dayBtn.m[dpOpen] = b.dataset.dpm; dpDraw(); });
  pop.querySelectorAll("[data-k]").forEach(b => b.onclick = () => { const f = c.onPick, k = b.dataset.k; dpClose(); f(k); });
}
$("#dpPop").addEventListener("click", e => { if (e.target.id === "dpPop") dpClose(); });
document.addEventListener("keydown", e => { if (e.key === "Escape" && dpOpen) dpClose(); });
const dkey = t => { const d = new Date(t); return d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0"); };
const hav = (a, b, c, d) => { const R = 6371000, r = Math.PI / 180, dl = (c - a) * r, dn = (d - b) * r, x = Math.sin(dl / 2) ** 2 + Math.cos(a * r) * Math.cos(c * r) * Math.sin(dn / 2) ** 2; return 2 * R * Math.asin(Math.sqrt(x)); };
const wx = lon => (lon + 180) / 360, wy = lat => { const s = Math.sin(lat * Math.PI / 180); return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI); };   // world fraction 0..1
function allTrack() { const m = new Map(); trk.concat(st.track || [], hd.pts()).forEach(p => m.set(p[0], p)); return journey.clean([...m.values()].sort((a, b) => a[0] - b[0])); }
// GPS spike (owner 2026-12-10: a fix 3 km off for a minute, then back = +6 km): 1-3 points >= 800 m from the points before and after them, the
// detour (out + back) at least 2.5 x the straight way between those two, within 60 min (a still phone stores a point per 10-60 min), out or back faster than 90 km/h: left out of the
// line, km and time, drawn apart as "odd" (out.odd, owner: "highlight để user biết chấm này khác lạ"). Same rule as HistLogic.spike.
journey.clean = pts => {
  const M = 800, V = 25, run = 3, real = p => p && p.length > 2 && p[1] != null, out = [], odd = []; let a = null;
  const sp = (r, c) => { if (c[0] - a[0] > 36e5 || hav(a[1], a[2], r[0][1], r[0][2]) < M) return false;
    const f0 = hav(a[1], a[2], r[0][1], r[0][2]), l0 = hav(r[r.length - 1][1], r[r.length - 1][2], c[1], c[2]); if (l0 < M || f0 + l0 < 2.5 * hav(a[1], a[2], c[1], c[2])) return false;
    const v = (x, y) => hav(x[1], x[2], y[1], y[2]) / Math.max(1, (y[0] - x[0]) / 1000), f = r[0], l = r[r.length - 1]; return v(a, f) > V || v(l, c) > V; };
  for (let i = 0; i < pts.length;) {
    const p = pts[i];
    if (!real(p)) { out.push(p); i++; continue; }
    let k = 0;
    if (a) for (let j = 1; j <= run && i + j < pts.length; j++) { const r = pts.slice(i, i + j); if (!r.every(real) || !real(pts[i + j])) break; if (sp(r, pts[i + j])) { k = j; break; } }
    if (k) { odd.push(...pts.slice(i, i + k)); i += k; continue; }
    out.push(p); a = p; i++;
  }
  const r = journey.snap(out); r.odd = odd; return r;
};
// GPS jitter (owner 2026-12-10: a phone left at home at night wanders tens to hundreds of metres): a point within
// max(100 m (the stop radius), twice the worse accuracy of the two (~95 %), at most 300 m) of the spot it stays at is drawn and counted AT that spot (time kept), so
// it adds no km, keeps the stop whole and draws one dot. A much sharper fix (accuracy under half) moves the spot to it.
// Same rule as HistLogic.Snap (phone day km / time).
// Speed at a point (owner 2026-12-10): the phone's GPS speed (5th field, kid 0.9.95, km/h) when it has one, else ~ straight-line
// distance / time from the point before (<= 20 min apart; a snapped still point reads 0 and shows nothing).
journey.spd = (p, q) => {
  if (p && p.length > 4 && p[4] >= 0) return t("where.spd", Math.round(p[4]));
  if (!q || q.length < 3 || p[0] <= q[0] || p[0] - q[0] > 12e5) return "";
  const v = Math.round(hav(q[1], q[2], p[1], p[2]) / ((p[0] - q[0]) / 1000) * 3.6);
  return v >= 1 ? t("where.spdAvg", v) : "";
};
journey.snap = pts => {
  let s = null;
  return pts.map(p => {
    if (!p || p.length < 3 || p[1] == null) return p;
    const acc = +p[3] || 0;
    if (s) { const j = Math.max(100, Math.min(300, 2 * Math.max(s.acc, acc))); if (hav(s.lat, s.lon, p[1], p[2]) <= j && !(acc > 0 && acc < s.acc / 2)) return [p[0], s.lat, s.lon, acc]; }
    s = { lat: p[1], lon: p[2], acc };
    return p;
  });
};
function stopsOf(pts) {
  const out = []; let c = null;
  for (const p of pts) {
    if (c && hav(c.lat, c.lon, p[1], p[2]) < 100) { c.n++; c.end = p[0]; c.lat += (p[1] - c.lat) / c.n; c.lon += (p[2] - c.lon) / c.n; }
    else { if (c) out.push(c); c = { start: p[0], end: p[0], lat: p[1], lon: p[2], n: 1 }; }
  }
  if (c) out.push(c);
  return out.filter(s => s.n >= 2 && s.end - s.start >= 5 * 60000);
}
// Journey (owner 2026-11-11: "rời nhà lúc hh:mm, tới trường lúc hh:mm"): each stop with its arrive / leave time, the trip
// between two stops (time, km) in between. Names: the parent's zones, else the day's first spot, else "a stop".
// "Left at" = the stop's last point: the phone stores the last same-spot fix right before the first moved one (Store.addTrack).
// Time on the move (owner 2026-12-07 "tổng thời gian di chuyển trong ngày", "khi nào đang di chuyển"): every span outside a
// stop (stopsOf: >= 5 min within 100 m) = moving: before the first stop, between stops, after the last one. "Moving now" =
// today, the newest point is outside the last stop and at most 15 min old.
journey.mv = (pts, sp, isToday) => {
  if (pts.length < 2) return { ms: 0, n: 0, now: false };
  const t0 = pts[0][0], t1 = pts[pts.length - 1][0]; let ms = 0, n = 0, prev = t0;
  for (const s of sp) { if (s.start > prev) { ms += s.start - prev; n++; } prev = Math.max(prev, s.end); }
  if (t1 > prev) { ms += t1 - prev; n++; }
  return { ms, n, now: !!isToday && t1 > prev && Date.now() - t1 < 15 * 60000 };
};
// The line above the km: the whole day while the timeline follows the end / now, else only up to the focused time
// (owner: "tính tới vị trí mà user focus"). Repainted by scrPaint as the thumb moves.
journey.mvHtml = (pts, sp, isToday, T) => {
  const cut = T != null && pts.length && T < pts[pts.length - 1][0];
  const p = cut ? pts.filter(q => q[0] <= T) : pts, s = cut ? sp.filter(x => x.start <= T).map(x => ({ ...x, end: Math.min(x.end, T) })) : sp;
  if (cut && p.length && p[p.length - 1][0] < T) p.push([T]);
  const km = a => { let d = 0; for (let i = 1; i < a.length; i++) if (a[i].length > 2) d += hav(a[i - 1][1], a[i - 1][2], a[i][1], a[i][2]); return (d / 1000).toLocaleString(lang, { minimumFractionDigits: 1, maximumFractionDigits: 1 }) + " km"; };
  const mv = journey.mv(p, s, isToday && !cut), all = cut ? journey.mv(pts, sp, false) : mv;
  // owner 2026-12-07: "Tính tới 9:20: quãng đường 12,5 km / tổng 50 km, thời gian 1h20 / tổng 2h"; whole day = no "tổng"
  const li = (icn, k, v, tot) => `<li>${ic(icn)} ${t(k)}: <b>${v}</b>${tot ? `<span class="mute"> / ${t("jr.tot")} ${tot}</span>` : ""}</li>`;
  return `${mv.now ? `<div><b>${dot("on")} ${t("jr.moving")}</b></div>` : ""}${cut ? `<div class="mute">${t("jr.until", hhmm(T))}</div>` : ""}<ul class="mvl">`
    + li("route", "jr.dist", km(p), cut && km(pts)) + li("timer", "jr.time", fmt(mv.ms) + ` <span class="mute">· ${t("jr.moveN", mv.n)}</span>`, cut && fmt(all.ms)) + `</ul>`;
};
function journey(pts, sp, home, isToday) {
  if (!sp.length) return `<div class="mute">${t("where.noStops")}</div>`;
  const lastT = pts[pts.length - 1][0], km = (a, b) => { let d = 0; for (let i = 1; i < pts.length; i++) if (pts[i][0] > a && pts[i][0] <= b) d += hav(pts[i - 1][1], pts[i - 1][2], pts[i][1], pts[i][2]); return d / 1000; };
  const kmS = v => v.toLocaleString(lang, { minimumFractionDigits: 1, maximumFractionDigits: 1 });
  return `<div class="jr">` + sp.map((s, i) => {
    const z = scrZone(s.lat, s.lon), atHome = !z && home && hav(home[1], home[2], s.lat, s.lon) < 150;
    const name = z || (atHome ? t("jr.start") : t("jr.place")), first = i === 0 && pts[0][0] >= s.start, here = s.end >= lastT;
    const tm = `<div class="jtm">${first ? "" : `<b>${hhmm(s.start)}</b>`}${here ? `<span class="on">${isToday ? t("jr.here") : t("jr.endDay")}</span>` : `<span>${hhmm(s.end)}</span>`}</div>`;
    const nx = sp[i + 1], trip = !here && nx ? `<button type="button" class="jrt stb" data-stt="${s.end}" aria-label="${esc(t("tl.go", hhmm(s.end)))}">${ic("footprints")} ${t("jr.trip", fmt(nx.start - s.end), kmS(km(s.end, nx.start)))}</button>` : "";
    return `<div class="jrs${here ? " here" : ""}">${tm}<span class="jrd">${z || !atHome ? "" : ic("house")}</span>
      <button type="button" class="stb" data-stt="${s.start}" aria-label="${esc(t("tl.go", hhmm(s.start)))}"><b>${esc(name)}</b><span class="mute">${fmt(s.end - s.start)}</span></button>
      <a class="jmap" href="https://www.google.com/maps?q=${+s.lat},${+s.lon}" target="_blank" rel="noopener" aria-label="Google Maps" title="Google Maps">${ic("map")}</a></div>${trip}`;
  }).join("") + `</div>` + (sp.some(s => scrZone(s.lat, s.lon)) ? "" : `<p class="mute" style="margin:8px 0 0">${ic("lightbulb")} ${t("jr.tip")}</p>`);
}
// "Nơi hay đến" (owner 2026-12-08, like Google Maps Timeline's monthly summary): Tuần / Tháng, ‹ ›. Page only: stops of every day in the
// range are clustered (150 m, or one saved zone = one place); per place total time, days visited, usual time = journey.usual (busiest slots of the day).
// Points: LAN = one /track?from=&to= per range (past ranges cached per kid), relay = the days already loaded + a button that loads
// the missing days (2 at a time, into hd's per-day cache). journey.stat is pure (tested with node); journey.pl* draw + wire.
journey.P = { m: "w", off: 0, rng: {}, ld: null };
journey.range = (m, off) => { const n = new Date(), y = n.getFullYear(), mo = n.getMonth(), d = n.getDate() - (n.getDay() + 6) % 7; return m === "w" ? { a: new Date(y, mo, d + 7 * off).getTime(), b: new Date(y, mo, d + 7 * off + 7).getTime() } : { a: new Date(y, mo + off, 1).getTime(), b: new Date(y, mo + off + 1, 1).getTime() }; };
// Usual time at a place (owner 2026-12-08: "ở nhà 10:22 - 15:24" was a median of arrive and leave mixing the night and the
// evening stays): time spent per 15-min slot of the day, the longest run of slots (may wrap midnight) with >= half the busiest
// slot's time. Returns minutes of the day {ar, lv}; ar > lv = across midnight.
journey.usual = h => {
  const mx = Math.max(...h), on = h.map(v => v > 0 && v >= mx / 2), N = h.length;
  if (!mx) return { ar: 0, lv: 0 };
  if (on.every(Boolean)) return { ar: 0, lv: 1440 };
  let best = [0, 0], st = on.indexOf(false);
  for (let j = 1, run = 0, from = 0; j <= N; j++) { const i = (st + j) % N; if (on[i]) { if (!run) from = i; run++; if (run > best[1]) best = [from, run]; } else run = 0; }
  return { ar: best[0] * 15, lv: (best[0] + best[1]) % N * 15 };
};
journey.stat = (pts, a, b, zf) => {
  const by = {}, pl = [], days = [];
  for (const p of pts) if (p[0] >= a && p[0] < b) (by[dkey(p[0])] = by[dkey(p[0])] || []).push(p);
  for (let T = a; T < b;) {
    const d = new Date(T), k = dkey(T), p = by[k] || []; T = new Date(d.getFullYear(), d.getMonth(), d.getDate() + 1).getTime();
    let km = 0; for (let i = 1; i < p.length; i++) km += hav(p[i - 1][1], p[i - 1][2], p[i][1], p[i][2]);
    const sp = stopsOf(p); days.push({ k, km: km / 1000, ms: journey.mv(p, sp, false).ms, has: p.length > 1, d });
    for (const s of sp) {
      const z = zf(s.lat, s.lon); let c = pl.find(x => z ? x.z === z : !x.z && hav(x.lat, x.lon, s.lat, s.lon) <= 150);
      if (!c) pl.push(c = { z, lat: s.lat, lon: s.lon, ms: 0, ds: new Set(), h: new Array(96).fill(0), best: null });
      const dur = s.end - s.start;
      c.ms += dur; c.ds.add(k);
      for (let x = s.start; x < s.end;) { const m = new Date(x), i = m.getHours() * 4 + (m.getMinutes() / 15 | 0), nx = Math.min(s.end, new Date(m.getFullYear(), m.getMonth(), m.getDate(), m.getHours(), (i % 4 + 1) * 15).getTime()); c.h[i] += nx - x; x = nx; }
      if (!c.best || dur > c.best.ms) c.best = { ms: dur, k, t: s.start };
    }
  }
  const act = days.filter(x => x.has), tk = days.reduce((a, x) => a + x.km, 0), tm = days.reduce((a, x) => a + x.ms, 0);
  return { days, n: act.length, km: tk, ms: tm, places: pl.sort((x, y) => y.ms - x.ms).slice(0, 5).map(c => ({ z: c.z, lat: c.lat, lon: c.lon, ms: c.ms, n: c.ds.size, ...journey.usual(c.h), best: c.best })) };
};
journey.pool = r => { const P = journey.P, m = new Map(); allTrack().forEach(p => m.set(p[0], p)); const R = P.rng[cur.id + "|" + r.a]; if (R) R.pts.forEach(p => m.set(p[0], p)); return journey.clean([...m.values()].sort((x, y) => x[0] - y[0])); };
journey.plHtml = () => {
  const P = journey.P, r = journey.range(P.m, P.off), nw = hd.new(), now = Date.now(), cl = x => String(Math.floor(x / 60)).padStart(2, "0") + ":" + String(x % 60).padStart(2, "0");
  if (nw && !fxRelay(cur)) {   // LAN: one range call; a finished range is never refetched
    const key = cur.id + "|" + r.a, R = P.rng[key];
    if (!R || (R.bad ? now - R.at > 30e3 : r.b > now && now - R.at > 300e3)) {
      const k = cur; P.rng[key] = { pts: R ? R.pts : [], at: now };
      call(k, `/track?from=${r.a}&to=${Math.min(r.b, now + 6e4)}`).then(j => { P.rng[key] = { pts: j.track || [], at: Date.now() }; }).catch(() => { P.rng[key] = { pts: R ? R.pts : [], at: Date.now(), bad: 1 }; }).finally(() => { if (cur === k) journey.plPaint(); });
    }
  }
  const S = journey.stat(journey.pool(r), r.a, r.b, scrZone), T = nw ? hd.T() : null;
  const miss = !nw || !fxRelay(cur) ? [] : S.days.filter(x => !x.has && x.k < dkey(now - 864e5) && T.days[x.k] && T.days[x.k].n > 1 && !T.pts[x.k]).map(x => x.k);
  const lab = P.m === "w" ? dm(S.days[0].k) + " - " + dm(S.days[6].k) : new Date(r.a).toLocaleDateString(lang, { month: "long", year: "numeric" });
  const mx = Math.max(0.1, ...S.days.map(x => x.km)), kmS = v => v.toLocaleString(lang, { minimumFractionDigits: 1, maximumFractionDigits: 1 }) + " km";
  const wk = P.m === "w", bars = S.days.map((x, i) => `<${wk ? 'button type="button" data-pld="' + x.k + '" aria-label="' + esc(dm(x.k) + ": " + kmS(x.km)) + '"' : "div"} title="${esc(dm(x.k) + ": " + kmS(x.km))}" style="flex:1 1 0;min-width:0;display:flex;flex-direction:column;justify-content:flex-end;align-items:center;gap:3px;height:64px;padding:0;border:0;background:none;cursor:pointer"><span style="width:100%;max-width:28px;height:${x.has ? Math.max(4, Math.round(x.km / mx * 44)) : 2}px;border-radius:4px 4px 0 0;background:${x.has ? "var(--primary)" : "var(--track)"}"></span><span class="mute" style="font-size:10px;line-height:12px">${P.m === "w" ? x.d.toLocaleDateString(lang, { weekday: "narrow" }) : (i % 5 === 0 ? x.d.getDate() : "&nbsp;")}</span></${wk ? "button" : "div"}>`).join("");
  const pls = S.places.map((c, i) => { const nm = c.z || t("pl.n", i + 1); return `<button type="button" class="stb" data-plp="${c.best.k}|${c.best.t}" style="display:flex;width:100%;align-items:center;gap:10px;text-align:left;min-height:52px;padding:6px 0;border-top:1px solid var(--line)"><span class="jrd" style="flex:none">${i + 1}</span><span style="flex:1;min-width:0"><b>${esc(nm)}</b><span class="mute" style="display:block">${t("pl.usual", cl(c.ar), cl(c.lv))}</span></span><span style="flex:none;text-align:right"><b>${fmt(c.ms)}</b><span class="mute" style="display:block">${t("pl.days", c.n)}</span></span></button>`; }).join("");
  const ld = P.ld && P.ld.of === cur.id;
  return `<div class="row" style="margin-bottom:10px"><div class="seg sp" style="margin:0" role="tablist"><button type="button" role="tab" data-plm="w" aria-selected="${P.m === "w"}">${t("pl.w")}</button><button type="button" role="tab" data-plm="m" aria-selected="${P.m === "m"}">${t("pl.m")}</button></div></div>
    <div class="row" style="margin-bottom:8px;flex-wrap:nowrap"><button type="button" data-plo="-1" aria-label="${esc(t("pl.prev"))}" style="width:44px;flex:none">${ic("chevron-left")}</button>${journey.plPick(r, lab)}<button type="button" data-plo="1" aria-label="${esc(t("pl.next"))}" style="width:44px;flex:none"${P.off >= 0 ? " disabled" : ""}>${ic("chevron-right")}</button></div>
    ${S.n ? `<ul class="mvl"><li>${ic("route")} ${t("jr.dist")}: <b>${kmS(S.km)}</b><span class="mute" style="display:block;margin-left:26px">${t("pl.avg", kmS(S.km / S.n))}</span></li><li>${ic("timer")} ${t("jr.time")}: <b>${fmt(S.ms)}</b><span class="mute" style="display:block;margin-left:26px">${t("pl.avg", fmt(S.ms / S.n))}</span></li></ul>
    <div style="display:flex;gap:${P.m === "w" ? 6 : 2}px;align-items:flex-end;margin:6px 0 10px">${bars}</div>
    ${pls ? `<h3 style="margin:8px 0 0">${ic("map-pin")} ${t("pl.top")}</h3>${pls}${S.places.some(c => c.z) ? "" : `<p class="mute" style="margin:8px 0 0">${ic("lightbulb")} ${t("jr.tip")}</p>`}` : ""}` : `<p class="mute">${t("pl.none")}</p>`}
    ${miss.length ? `<button type="button" data-pll="1" style="width:100%;margin-top:10px"${ld ? " disabled" : ""}>${ic(ld ? "refresh-cw" : "download")} ${ld ? t("pl.loading", P.ld.done, P.ld.n) : t("pl.load", miss.length)}</button>` : ""}`;
};
// The range label opens the shared day picker (owner 2026-12-08 "chưa có time picker chọn tuần, chọn tháng"): any day jumps to its week / month.
journey.plPick = (r, lab) => {
  const P = journey.P, td = dkey(Date.now()), a0 = allTrack()[0], old = st.hist && st.hist.oldest ? dkey(st.hist.oldest) : a0 ? dkey(a0[0]) : td;
  dayBtn("pl", { sel: dkey(r.a), metrics: P.mets, min: old < td ? old : td, max: td, onPick: k => {
    const d = new Date(+k.slice(0, 4), +k.slice(5, 7) - 1, +k.slice(8, 10), 12), n = new Date();
    if (P.m === "w") { const mon = x => { const y = new Date(x.getFullYear(), x.getMonth(), x.getDate() - (x.getDay() + 6) % 7, 12); return y.getTime(); }; P.off = Math.round((mon(d) - mon(n)) / 6048e5); }
    else P.off = (d.getFullYear() - n.getFullYear()) * 12 + d.getMonth() - n.getMonth();
    P.off = Math.min(0, P.off); journey.plPaint();
  } });
  return `<button type="button" class="dpb sp" data-dp="pl" aria-haspopup="dialog" style="justify-content:center">${ic("calendar")} ${esc(lab)}</button>`;
};
journey.plPaint = () => { const e = $("#plc"); if (e) { e.innerHTML = journey.plHtml(); journey.plWire(e); dpBind(e); } };
journey.plWire = e => {
  const P = journey.P;
  e.onclick = ev => {
    const q = s => ev.target.closest(s);
    let b;
    if (b = q("[data-plm]")) { P.m = b.dataset.plm; P.off = 0; journey.plPaint(); }
    else if (b = q("[data-plo]")) { P.off = Math.min(0, P.off + +b.dataset.plo); journey.plPaint(); }
    else if (b = q("[data-pld],[data-plp]")) {
      const [k, T0] = (b.dataset.pld || b.dataset.plp).split("|"); trkDay = k; mv = null; whereTab($("#body"));
      const m = $("#map"); if (m) m.scrollIntoView({ block: "center", behavior: "smooth" });
      if (T0 && tl.pts.length) scrSet(+T0);
    } else if ((b = q("[data-pll]")) && !b.disabled) journey.plLoad();
  };
};
journey.plLoad = () => {   // relay: missing past days, 2 at a time, into hd's cache (the day view reuses them)
  const P = journey.P, k = cur, T = hd.T(), r = journey.range(P.m, P.off), now = Date.now();
  const q = journey.stat([], r.a, r.b, scrZone).days.filter(x => x.k < dkey(now - 864e5) && T.days[x.k] && T.days[x.k].n > 1 && !T.pts[x.k]).map(x => x.k);
  if (!q.length) return; const L = P.ld = { of: k.id, n: q.length, done: 0 }, alive = () => cur === k && hd.td === T && P.ld === L;
  const one = async day => {
    const j0 = await call(k, "/logday", "POST", { day }), asked = +j0.asked || 0, fresh = x => x && (!asked || +x.at >= asked); let X = j0.logday;
    for (let i = 0; !fresh(X) && i < 25 && alive(); i++) { await new Promise(s => setTimeout(s, 3000)); X = (await call(k, "/logday?day=" + day).catch(() => ({}))).logday; }
    if (fresh(X)) { if (X.tdays) Object.assign(T.days, X.tdays); T.pts[day] = X.trk || []; }
  };
  const run = async () => { while (q.length && alive()) { const d = q.shift(); try { await one(d); } catch (e) { /* skip this day */ } L.done++; if (alive()) journey.plPaint(); } };
  journey.plPaint(); Promise.all([run(), run()]).finally(() => { if (P.ld === L) P.ld = null; if (cur === k) journey.plPaint(); });
};
function fitView(pts, w, h) {
  const xs = pts.map(p => wx(p[2])), ys = pts.map(p => wy(p[1])), x0 = Math.min(...xs), x1 = Math.max(...xs), y0 = Math.min(...ys), y1 = Math.max(...ys);
  let z = 17; while (z > 2 && ((x1 - x0) * 256 * 2 ** z > w - 70 || (y1 - y0) * 256 * 2 ** z > h - 70)) z--;
  return { z, fx: (x0 + x1) / 2, fy: (y0 + y1) / 2 };
}
function drawMap(pts) {
  const box = $("#map"); if (!box) return;
  const w = box.clientWidth || 340, h = 260, { html, S, left, top } = mapTiles(box, mv, w, h);
  const xy = pts.map(p => [wx(p[2]) * S - left, wy(p[1]) * S - top]);
  const line = xy.map(q => q.map(v => v.toFixed(1)).join(",")).join(" ");
  const last = pts.length - 1, r = pts.length > 150 ? 3 : 5;
  const dots = xy.map((q, i) => `<circle data-i="${i}" cx="${q[0].toFixed(1)}" cy="${q[1].toFixed(1)}" r="${i === 0 || i === last ? 8 : r}" fill="${i === 0 ? "#16a34a" : i === last ? "#dc2626" : "#2563eb"}" stroke="#fff" stroke-width="2"/>`).join("");
  // odd points (journey.clean: GPS spike): hollow dashed orange, off the line, tap = why
  const odd = (tl.odd || []).map((p, i) => `<circle data-o="${i}" cx="${(wx(p[2]) * S - left).toFixed(1)}" cy="${(wy(p[1]) * S - top).toFixed(1)}" r="7" fill="#fff" fill-opacity=".85" stroke="#f59e0b" stroke-width="3" stroke-dasharray="4 3"/>`).join("");
  const zs = ((edit || st.rules || {}).zones || []).filter(zoneOk).map(z => {
    const mpp = 156543.03392 * Math.cos(+z.lat * Math.PI / 180) / 2 ** mv.z, cx = wx(+z.lng) * S - left, cy = wy(+z.lat) * S - top;
    return `<circle cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" r="${Math.max(3, (z.r || 150) / mpp).toFixed(1)}" fill="#16a34a" fill-opacity=".14" stroke="#16a34a" stroke-width="2" style="pointer-events:none"/><text x="${cx.toFixed(1)}" y="${cy.toFixed(1)}" text-anchor="middle" font-size="12" font-weight="600" fill="#166534" stroke="#fff" stroke-width="3" paint-order="stroke" style="pointer-events:none">${esc(z.name)}</text>`;
  }).join("");
  const l = tl.loc, showLoc = l && (!pts.length || l.t > pts[last][0]);
  const locPin = showLoc ? (() => {
    const lx = wx(l.lng) * S - left, ly = wy(l.lat) * S - top;
    const mpp = 156543.03392 * Math.cos(l.lat * Math.PI / 180) / 2 ** mv.z;
    const ar = Math.min(80, Math.max(14, (l.acc || 0) / mpp));
    return `<circle cx="${lx.toFixed(1)}" cy="${ly.toFixed(1)}" r="${ar.toFixed(1)}" fill="#2563eb" fill-opacity=".14" stroke="#2563eb" stroke-opacity=".35" stroke-width="1.5" style="pointer-events:none"/><circle cx="${lx.toFixed(1)}" cy="${ly.toFixed(1)}" r="8" fill="#2563eb" stroke="#fff" stroke-width="3" style="pointer-events:none"/>`;
  })() : "";
  // the whole day faded, the part already "passed" on the timeline solid, the kid's marker at the scrubber time on top
  box.innerHTML = `<div class="layer" id="mlayer">${html}<svg width="${w}" height="${h}" style="left:0;top:0">${zs}${line ? `<polyline points="${line}" fill="none" stroke="#2563eb" stroke-width="3" stroke-opacity=".3" stroke-linejoin="round" style="pointer-events:none"/>` : ""}<polyline id="mPass" points="" fill="none" stroke="#2563eb" stroke-width="4" stroke-opacity=".9" stroke-linejoin="round" stroke-linecap="round" style="pointer-events:none"/>${dots}${odd || ""}${locPin}<g id="mNow" style="pointer-events:none"></g></svg></div>
    ${mapZB()}${mapAttr}${tileDead ? mapFail() : ""}`;
  box.querySelectorAll("circle[data-i]").forEach(c => c.onclick = () => { if (box._moved) return; const i = +c.dataset.i, p = pts[i], v = journey.spd(p, pts[i - 1]); $("#mapInfo").textContent = `${hhmm(p[0])} · ${t("acc", "±" + Math.round(p[3] || 0))}${v ? " · " + v : ""}`; scrPlay(false); scrSet(p[0], false); });
  box.querySelectorAll("circle[data-o]").forEach(c => c.onclick = () => { if (box._moved) return; const p = tl.odd[+c.dataset.o]; $("#mapInfo").innerHTML = `<b style="color:#d97706">${ic("triangle-alert")} ${t("where.odd")}</b> · ${hhmm(p[0])} · ${t("acc", "±" + Math.round(p[3] || 0))}<br>${t("where.oddWhy")}`; });
  if (pts.length) scrPaint(false);
}
// --- timeline scrubber (Google Maps Timeline / Life360 history): one track for the day, thumb = a moment, the map shows where ---
// tl.pts/sp/t0/t1 are set by whereTab; tl.t is the thumb time, tl.live = follow "now" (today) / the end of the day.
// spd = replay speed, index into TL_SPD (owner 2026-11-23: "play đang nhanh quá"); remembered per browser
const tl = { day: "", t: 0, t0: 0, t1: 0, pts: [], sp: [], live: true, play: false, raf: 0, last: 0, drag: false, mode: "osm", loc: null, spd: (() => { try { const v = localStorage.getItem("kg.tlSpd"); return v !== null && +v >= 0 && +v <= 3 ? +v : 1; } catch (e) { return 1; } })() };
function scrZone(lat, lng) { const z = ((edit || (st && st.rules) || {}).zones || []).filter(zoneOk).find(z => hav(+z.lat, +z.lng, lat, lng) <= (+z.r || 150)); return z ? z.name : ""; }
function scrAt(T) {   // where the kid was at T: null before the first point; linear between neighbours; a stop snaps to its centre
  const p = tl.pts; if (!p.length || T < p[0][0]) return null;
  let lo = 0, hi = p.length - 1; while (lo < hi) { const m = (lo + hi + 1) >> 1; if (p[m][0] <= T) lo = m; else hi = m - 1; }
  const s = tl.sp.find(s => T >= s.start && T <= s.end);
  if (s) return { lat: s.lat, lng: s.lon, i: lo, stop: s };
  if (lo === p.length - 1) return { lat: p[lo][1], lng: p[lo][2], i: lo, end: true };
  const a = p[lo], b = p[lo + 1], f = Math.min(1, (T - a[0]) / ((b[0] - a[0]) || 1));
  if (hav(a[1], a[2], b[1], b[2]) < 100) return { lat: a[1], lng: a[2], i: lo, still: true, gap: [a[0], b[0]] };
  return { lat: a[1] + (b[1] - a[1]) * f, lng: a[2] + (b[2] - a[2]) * f, i: lo, move: true, gap: [a[0], b[0]] };
}
function scrText(T, P) {
  if (!P) return t("tl.none");
  const z = scrZone(P.lat, P.lng);
  if (P.stop) return (z ? t("tl.atZ", esc(z)) : t("tl.stay")) + ` (${hhmm(P.stop.start)}–${hhmm(P.stop.end)})`;
  if (P.end) return t("tl.last", hhmm(tl.pts[P.i][0])) + (z ? " · " + t("tl.atZ", esc(z)) : "");
  if (P.still) return z ? t("tl.atZ", esc(z)) : t("tl.stay");
  return t("tl.move") + (P.gap[1] - P.gap[0] > 30 * 60000 ? ` · ${t("tl.gap", hhmm(P.gap[0]), hhmm(P.gap[1]))}` : "");
}
function scrPaint(follow) {
  const T = tl.t, P = scrAt(T), R = $("#scR");
  if (R && !tl.drag) R.value = T;
  const L = $("#scL"); if (L) L.innerHTML = `<b>${hhmm(T)}</b><span>${scrText(T, P)}</span>`;
  const mt = $("#mvTot"); if (mt) mt.innerHTML = journey.mvHtml(tl.pts, tl.sp, tl.day === dkey(Date.now()), tl.live ? null : T);
  const pf = $("#scPf"); if (pf) pf.style.width = (tl.t1 > tl.t0 ? (T - tl.t0) / (tl.t1 - tl.t0) * 100 : 100).toFixed(2) + "%";
  if (R) R.setAttribute("aria-valuetext", `${hhmm(T)}, ${(L && L.lastChild ? L.lastChild.textContent : "")}`);
  const box = $("#map"), r = box && box._r, pass = $("#mPass"), now = $("#mNow"); if (!r || !pass || !now) return;
  const px = (lat, lng) => [wx(lng) * r.S - r.left, wy(lat) * r.S - r.top];
  const q = P ? tl.pts.slice(0, P.i + 1).map(p => px(p[1], p[2])) : [];
  if (P) q.push(px(P.lat, P.lng));
  pass.setAttribute("points", q.map(c => c[0].toFixed(1) + "," + c[1].toFixed(1)).join(" "));
  if (!P) { now.innerHTML = ""; return; }
  const [x, y] = q[q.length - 1];
  now.innerHTML = `<circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="17" fill="#2563eb" fill-opacity=".2"/><circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="9" fill="#2563eb" stroke="#fff" stroke-width="3"/>`;
  if (follow && (x < 30 || y < 30 || x > r.w - 30 || y > r.h - 30) && !box.classList.contains("drag")) { mv.fx = wx(P.lng); mv.fy = wy(P.lat); drawMap(tl.pts); }
}
function scrSet(T, follow = true) { tl.t = Math.max(tl.t0, Math.min(tl.t1, T)); tl.live = tl.t >= tl.t1 - 1000; scrPaint(follow); }
function scrBtn() {
  const b = $("#scP"); if (!b) return;
  b.setAttribute("aria-pressed", tl.play); b.setAttribute("aria-label", t(tl.play ? "tl.pause" : "tl.play")); b.title = t(tl.play ? "tl.pause" : "tl.play");
  b.innerHTML = ic(tl.play ? "pause" : "play");
}
function scrPlay(on) {
  cancelAnimationFrame(tl.raf); tl.play = !!on && tl.pts.length > 1;
  if (tl.play) {
    if (tl.t >= tl.t1 - 1000 || tl.t < tl.pts[0][0]) tl.t = tl.pts[0][0];   // from the start; skip the empty morning before the first fix
    tl.last = performance.now(); tl.raf = requestAnimationFrame(scrTick); scrPaint(true);
  }
  scrBtn();
}
function scrTick(now) {
  if (!tl.play) return;
  if (!$("#scR")) { tl.play = false; return; }   // left the tab
  const dt = Math.min(100, now - tl.last); tl.last = now;
  // speed in "minutes of the day per second": 0.5x = 5, 1x = 15, 2x = 30, 4x = 60 (was the whole day in 12 s = ~120);
  // a stop (standing still) plays 8x faster: nothing moves there
  const inStop = tl.sp.some(x => tl.t >= x.start && tl.t < x.end);
  tl.t = Math.min(tl.t1, tl.t + [5, 15, 30, 60][tl.spd] * 60 * dt * (inStop ? 8 : 1));
  tl.live = false; scrPaint(true);
  if (tl.t >= tl.t1) { tl.live = true; return scrPlay(false); }
  tl.raf = requestAnimationFrame(scrTick);
}
function scrHtml(pts) {
  const one = pts.length < 2, span = tl.t1 - tl.t0, pc = x => span > 0 ? Math.max(0, Math.min(100, (x - tl.t0) / span * 100)) : 0;
  return `<div class="tln"><div class="scH"><button type="button" id="scP" ${one ? `disabled title="${esc(t("tl.one"))}"` : ""} aria-pressed="${tl.play}" aria-label="${esc(t(tl.play ? "tl.pause" : "tl.play"))}">${ic(tl.play ? "pause" : "play")}</button>
    <div class="scL" id="scL" aria-live="off"></div></div>
    <div class="scW"><div class="scK"><b class="pf" id="scPf"></b>${tl.sp.map(s => `<i style="left:${pc(s.start).toFixed(2)}%;width:${Math.max(0.8, pc(s.end) - pc(s.start)).toFixed(2)}%"></i>`).join("")}</div>
    <input type="range" id="scR" min="${tl.t0}" max="${tl.t1}" step="1000" value="${tl.t}" ${span > 0 ? "" : "disabled"} aria-label="${esc(t("tl.aria"))}"></div>
    <div class="scA"><span>${hhmm(tl.t0)}</span><span>${tl.day === dkey(Date.now()) ? t("tl.now") : hhmm(tl.t1)}</span></div>
    <div class="scN"><button type="button" id="scPrev" ${one ? "disabled" : ""} aria-label="${esc(t("tl.prev"))}" title="${esc(t("tl.prev"))}">${ic("chevron-left")}</button>
    <button type="button" id="scSpd" aria-label="${esc(t("tl.spd"))}" title="${esc(t("tl.spd"))}">${["0.5×", "1×", "2×", "4×"][tl.spd]}</button>
    <button type="button" id="scNext" ${one ? "disabled" : ""} aria-label="${esc(t("tl.next"))}" title="${esc(t("tl.next"))}">${ic("chevron-right")}</button></div></div>`;
}
function scrWire() {
  const R = $("#scR"); if (!R) return;
  R.oninput = () => { if (tl.play) scrPlay(false); scrSet(+R.value, true); };
  R.onpointerdown = () => { tl.drag = true; if (tl.play) scrPlay(false); };
  R.onpointerup = R.onpointercancel = R.onchange = () => { tl.drag = false; };
  R.onkeydown = e => {   // arrows 5 min (shift: 30), page keys 1 h; Home/End stay native
    const m = { ArrowLeft: -5, ArrowDown: -5, ArrowRight: 5, ArrowUp: 5, PageDown: -60, PageUp: 60 }[e.key]; if (m == null) return;
    e.preventDefault(); if (tl.play) scrPlay(false); scrSet(tl.t + m * 60000 * (e.shiftKey && Math.abs(m) === 5 ? 6 : 1));
  };
  const b = $("#scP"); if (b) b.onclick = () => scrPlay(!tl.play);
  // prev / next: one step per moving point, a stop counts as one step (its start)
  const step = dir => {
    const ev = [...new Set([...tl.pts.filter(p => !tl.sp.some(x => p[0] > x.start && p[0] <= x.end)).map(p => p[0]), ...tl.sp.map(x => x.start)])].sort((a, c) => a - c);
    const T = dir > 0 ? ev.find(v => v > tl.t + 1000) : ev.filter(v => v < tl.t - 1000).pop();
    if (tl.play) scrPlay(false);
    scrSet(T != null ? T : dir > 0 ? tl.t1 : tl.t0, true);
  };
  const pv = $("#scPrev"), nx = $("#scNext"), sp = $("#scSpd");
  if (pv) pv.onclick = () => step(-1);
  if (nx) nx.onclick = () => step(1);
  if (sp) sp.onclick = () => { tl.spd = (tl.spd + 1) % 4; sp.textContent = ["0.5×", "1×", "2×", "4×"][tl.spd]; try { localStorage.setItem("kg.tlSpd", tl.spd); } catch (e) { /* private window */ } };
  document.querySelectorAll("[data-stt]").forEach(x => x.onclick = () => { scrPlay(false); scrSet(+x.dataset.stt); });
  scrPaint(false);
}
// Place picker (Google Maps / Life360 "add place"): the map moves under a fixed centre pin; tap a spot to jump there.
// Coordinates are an optional fold-out. Resolves {name, lat, lng, r} or false.
const unwy = fy => Math.atan(Math.sinh(Math.PI * (1 - 2 * fy))) * 180 / Math.PI;
function pickPlace(z0) {
  const l = st && st.location, has = zoneOk(z0), c = has ? [+z0.lat, +z0.lng] : l ? [+l.lat, +l.lng] : [16, 106];
  const v = { z: has || l ? 16 : 5, fx: wx(c[1]), fy: wy(c[0]) };
  let rad = +z0.r || 150, wf = Array.isArray(z0.wifi) ? z0.wifi.slice() : [];
  const at = () => ({ lat: +unwy(v.fy).toFixed(6), lng: +(v.fx * 360 - 180).toFixed(6) });
  const others = ((edit || st.rules || {}).zones || []).filter(x => x !== z0 && zoneOk(x));
  return sheet(`<div class="dp zp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("map-pin", t(has ? "zone.edit" : "zone.add"))}
    <input id="zpN" maxlength="40" placeholder="${esc(t("zone.namePh"))}" aria-label="${esc(t("zone.name"))}" value="${esc(z0.name || "")}">
    <div class="map" id="zpM"><div class="layer" id="zpL"></div><span class="zpin" aria-hidden="true">${ic("map-pin")}</span>
      ${mapZB()}${mapAttr}</div>
    <p class="mute" style="margin:6px 0 10px">${ic("pointer")} ${t(has || l ? "zone.drag" : "zone.far")}</p>
    <label class="row zpr">${t("zone.r")} <input type="range" id="zpR" min="50" max="2000" step="50" value="${rad}"> <b id="zpRv">${rad} m</b></label>
    ${l ? `<button type="button" id="zpK" style="width:100%;margin-top:8px">${ic("user")} ${t("zone.kid")}</button>` : ""}
    <div class="zpw" style="margin-top:12px"><b>${ic("wifi")} ${t("zone.wifi")}</b>
      <p class="mute" style="margin:4px 0 8px">${t("zone.wifiTip")}</p><div id="zpWl"></div>
      <div class="row"><button type="button" id="zpWb" style="width:100%">${ic("wifi")} ${t("zone.wifiGet")}</button></div>
      <p class="mute" id="zpWn" style="margin:6px 0 0"></p></div>
    <details class="zpc"><summary>${t("zone.coord")}</summary><div class="row" style="margin-top:8px"><input id="zpLa" inputmode="decimal" placeholder="${esc(t("lat"))}" aria-label="${esc(t("lat"))}" style="width:8.5em"><input id="zpLo" inputmode="decimal" placeholder="${esc(t("lng"))}" aria-label="${esc(t("lng"))}" style="width:8.5em"><button type="button" id="zpG">${t("zone.go")}</button></div></details>
    <div class="row" style="margin-top:14px"><button type="button" class="sp" id="zpX">${t("cancel")}</button><button type="button" class="pri sp" id="zpS">${ic("check")} ${t("zone.save")}</button></div></div>`, (pop, done) => {
    const box = pop.querySelector("#zpM"), lay = pop.querySelector("#zpL"), H = 260;
    const fill = () => { const p = at(); pop.querySelector("#zpLa").value = p.lat; pop.querySelector("#zpLo").value = p.lng; };
    const draw = () => {
      const w = box.clientWidth || 340, n = 2 ** v.z, { html, S, left, top } = mapTiles(box, v, w, H);
      const mpp = lat => 156543.03392 * Math.cos(lat * Math.PI / 180) / n;
      const ring = (lat, lng, r, me) => { const cx = wx(lng) * S - left, cy = wy(lat) * S - top;
        return `<circle cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" r="${Math.max(4, r / mpp(lat)).toFixed(1)}" fill="${me ? "#dc2626" : "#16a34a"}" fill-opacity="${me ? ".16" : ".1"}" stroke="${me ? "#dc2626" : "#16a34a"}" stroke-width="2" ${me ? "" : 'stroke-dasharray="5 4"'}/>`; };
      const kid = l ? (() => { const cx = wx(+l.lng) * S - left, cy = wy(+l.lat) * S - top; return `<circle cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" r="7" fill="#2563eb" stroke="#fff" stroke-width="2.5"/>`; })() : "";
      const p = at();
      lay.style.transform = "";
      lay.innerHTML = html + `<svg width="${w}" height="${H}" style="left:0;top:0;pointer-events:none">${others.map(x => ring(+x.lat, +x.lng, +x.r || 150)).join("")}${ring(p.lat, p.lng, rad, 1)}${kid}</svg>`;
    };
    // tap = put the centre here; double-tap then zooms in at that (new) centre
    mapCtl(box, () => v, draw, { after: fill, dblCentre: true, tap: (x, y) => { const S = 256 * 2 ** v.z; v.fx += (x - (box.clientWidth || 340) / 2) / S; v.fy += (y - H / 2) / S; return true; } });
    // Wi-Fi of this place: BSSIDs the kid phone reports in state.net (needs location permission + location on, else absent)
    const nowW = () => { const n = st && st.net; return n && n.bssid ? n : null; };
    const wfPaint = () => {
      pop.querySelector("#zpWl").innerHTML = wf.map((b, i) => `<div class="row" style="margin:0 0 6px"><span class="sp mute" style="font-family:monospace;overflow-wrap:anywhere">${ic("wifi")} ${esc(b)}</span><button type="button" class="bad" data-wd="${i}" aria-label="${esc(t("zone.wifiDel"))}">${ic("trash-2")}</button></div>`).join("");
      pop.querySelectorAll("[data-wd]").forEach(x => x.onclick = () => { wf.splice(+x.dataset.wd, 1); wfPaint(); });
      const n = nowW(); pop.querySelector("#zpWn").textContent = n ? t("zone.wifiNow", (n.ssid ? n.ssid + " · " : "") + n.bssid) : t("zone.wifiNone");
    };
    pop.querySelector("#zpWb").onclick = () => {
      const n = nowW(); if (!n) return toast("warn|" + t("zone.wifiNone"));
      if (wf.includes(n.bssid)) return toast("warn|" + t("zone.wifiDup"));
      if (wf.length >= 5) return toast("warn|" + t("zone.wifiFull"));
      wf.push(n.bssid); wfPaint(); toast("ok|" + t("zone.wifiAdded", n.ssid || n.bssid));
    };
    wfPaint();
    const rr = pop.querySelector("#zpR"); rr.oninput = () => { rad = +rr.value; pop.querySelector("#zpRv").textContent = rad + " m"; draw(); };
    const k = pop.querySelector("#zpK"); if (k) k.onclick = () => { v.fx = wx(+l.lng); v.fy = wy(+l.lat); v.z = Math.max(v.z, 16); draw(); fill(); };
    pop.querySelector("#zpG").onclick = () => {
      const la = parseFloat(String(pop.querySelector("#zpLa").value).replace(",", ".")), lo = parseFloat(String(pop.querySelector("#zpLo").value).replace(",", "."));
      if (!(Math.abs(la) <= 85) || !(Math.abs(lo) <= 180)) return toast("warn|" + t("zone.badCoord"));
      v.fx = wx(lo); v.fy = wy(la); v.z = Math.max(v.z, 15); draw();
    };
    pop.querySelector("#zpX").onclick = () => done(false);
    pop.querySelector("#zpS").onclick = () => {
      const nm = pop.querySelector("#zpN"), name = nm.value.trim().slice(0, 40);
      if (!name) { toast("warn|" + t("zone.noName")); nm.focus(); return; }
      done({ name, ...at(), r: rad, wifi: wf });
    };
    requestAnimationFrame(() => { draw(); fill(); if (!has) pop.querySelector("#zpN").focus(); });
  });
}
// --- app mode: history calendar -------------------------------------------------
const histPath = () => "k=" + b64u(cur.target) + "&p=" + encodeURIComponent(cur.via === "lan" ? "api/state" : "c/" + encodeURIComponent(cur.id) + "/state");
async function pickDay(d) {
  const k = cur;
  try {
    const r = await fetch("/app/history/day?" + histPath() + "&d=" + encodeURIComponent(d));
    if (!r.ok) throw 0;
    const j = (await r.json()).body; if (!j) throw 0;
    if (cur !== k) return;
    const s = j.state !== undefined ? j.state : j;
    if (!s || !s.apps || !s.rules) throw 0;   // validate before touching any live global: a bad file must leave polling and `st` alone
    clearInterval(timer); screenStop();
    st = s; pendingRules = null; seenAt = 0; cachedAt = 0; lastErr = "";
    edit = norm(structuredClone(st.rules)); viewDay = d; tab = "home"; trk = []; trkLoaded = 0; render(); try { if (!(history.state && history.state.day)) history.pushState({ kg: navLvl() + 1, day: 1 }, ""); } catch {}
  } catch { toast("err|" + t("hist.fail", dm(d))); }
}
function histTab(b) {
  if (histDays === null) {
    histDays = [];
    fetch("/app/history/days?" + histPath()).then(r => r.json()).then(a => { histDays = Array.isArray(a) ? a : []; if (tab === "hist" && $("#body")) histTab($("#body")); }).catch(() => { histDays = []; });
  }
  const today = dkey(Date.now());
  b.innerHTML = `<div class="card"><h2>${ic("history")} ${t("hist.h")}</h2>
    ${dayBtn("app", { sel: viewDay || today, days: histDays, onPick: k => { if (k === today) { tab = "home"; open(cur); dayOff(); } else pickDay(k); } })}
    <p class="mute" style="margin-top:10px">${histDays.length ? t("hist.pick") : t("hist.none")}</p></div>`;
  dpBind(b);
}

function whereTab(b) {
  const l0 = st.location, lLng = l0 && (l0.lng ?? l0.lon), lan = cur.via === "lan";
  const l = l0 && l0.lat != null && lLng != null && Number.isFinite(+l0.lat) && Number.isFinite(+lLng)
    && Math.abs(+l0.lat) <= 90 && Math.abs(+lLng) <= 180
    ? { lat: +l0.lat, lng: +lLng, acc: +l0.acc || 0, t: +l0.t || 0 } : null;
  if (lan && !viewDay && !hd.new() && Date.now() - trkLoaded > 60000) {
    trkLoaded = Date.now();
    call(cur, "/track?days=7").then(j => { trk = j.track || []; const f = document.activeElement && document.activeElement.id; if (tab === "where" && $("#body") && !(f && /^f-/.test(f)) && !tl.drag) whereTab($("#body")); }).catch(() => {});
  }
  const all = allTrack(), today = dkey(Date.now()), yest = dkey(Date.now() - 864e5);
  const nw = hd.new() && !viewDay, T = nw ? hd.T() : null;   // kid app >= 0.9.83: any past day, km badges from the phone's day summary
  const keys = [...new Set([today, yest].concat(all.map(p => dkey(p[0]))))].sort().reverse();
  if (!trkDay || !(nw ? trkDay <= today : keys.includes(trkDay))) trkDay = today;
  if (nw) hd.where(trkDay, () => { if (tab === "where" && $("#body") && !tl.drag) whereTab($("#body")); });
  const pts = all.filter(p => dkey(p[0]) === trkDay);
  // km per day under each date in the calendar (owner 2026-11-16), same sum as the day's own "x km"
  const dayM = {}; for (let i = 1; i < all.length; i++) { const k = dkey(all[i][0]); if (k === dkey(all[i - 1][0])) dayM[k] = (dayM[k] || 0) + hav(all[i - 1][1], all[i - 1][2], all[i][1], all[i][2]); }
  const kmL = {}; for (const k in dayM) if (dayM[k] >= 50) kmL[k] = (dayM[k] / 1000).toLocaleString(lang, { maximumFractionDigits: dayM[k] < 10e3 ? 1 : 0 }) + " km";
  // metrics for the picker: km and time on the move; the last 2 days from the points (same as the day's own totals), older from the phone's summary (mv: kid 0.9.88)
  const kmV = {}, mvV = {}; for (const k in dayM) kmV[k] = dayM[k] / 1000;
  for (const k of new Set(all.map(p => dkey(p[0])))) { const q = all.filter(p => dkey(p[0]) === k); mvV[k] = journey.mv(q, stopsOf(q), false).ms; }
  if (nw) for (const k in T.days) if (k < yest) { kmV[k] = T.days[k].km || 0; if (T.days[k].mv != null) mvV[k] = T.days[k].mv; }
  const dur = n => { const m = Math.round(n / 60000); return m < 60 ? t("dp.m", m) : t("dp.hm", Math.floor(m / 60), String(m % 60).padStart(2, "0")); };
  const kmT = n => n.toLocaleString(lang, { maximumFractionDigits: n < 10 ? 1 : 0 }) + " km";
  const mets = [{ id: "km", icon: "route", lbl: "dp.km", v: kmV, cell: n => n >= 0.05 ? kmT(n) : "", tot: kmT }];
  if (Object.values(mvV).some(x => x > 0)) mets.push({ id: "mv", icon: "clock", lbl: "dp.mv", v: mvV, cell: n => n >= 60000 ? dur(n) : "", tot: fmt, note: nw && kidOld("0.9.89") ? t("dp.mvOld") : "" });
  journey.P.mets = mets;   // the Nơi hay đến picker shows the same per-day values
  if (nw) for (const k in T.days) if (k < yest && T.days[k].km >= 0.05) kmL[k] = hd.km(T.days[k].km);
  const oldest = nw ? [...Object.keys(T.days), st.hist.oldest > 0 ? dkey(st.hist.oldest) : today, ...keys].sort()[0] : "";
  const sp = stopsOf(pts), home = pts.length ? pts[0] : null;
  const S = viewDay ? null : ruleSecs(edit);
  // timeline range: today 00:00 -> now, a past day its first -> last point
  const isToday = trkDay === today, [yy, mm, dd] = trkDay.split("-").map(Number);
  if (tl.day !== trkDay) { scrPlay(false); tl.day = trkDay; tl.live = true; }
  tl.pts = pts; tl.sp = sp; tl.loc = isToday ? l : null; tl.odd = (all.odd || []).filter(p => dkey(p[0]) === trkDay);
  tl.t0 = isToday ? new Date(yy, mm - 1, dd).getTime() : pts.length ? pts[0][0] : 0;
  tl.t1 = isToday ? Math.max(Date.now(), pts.length ? pts[pts.length - 1][0] : 0) : pts.length ? pts[pts.length - 1][0] : 0;
  tl.t = tl.live || tl.play ? (tl.play ? tl.t : tl.t1) : Math.max(tl.t0, Math.min(tl.t1, tl.t));
  const mode = l && tl.mode === "gmap" ? "gmap" : "osm";
  const viewPts = pts.length ? pts : (isToday && l ? [[l.t, l.lat, l.lng, l.acc]] : []);
  const zNow = l ? scrZone(l.lat, l.lng) : "";
  const mapSwitch = l ? `<div class="seg" role="tablist" style="margin:8px 0 0"><button type="button" role="tab" id="wModeOsm" aria-selected="${mode === "osm"}">${ic("map")} ${t("where.map")}</button><button type="button" role="tab" id="wModeGm" aria-selected="${mode === "gmap"}">${ic("globe")} ${t("where.gmapTab")}</button></div>` : "";
  const mapBody = mode === "gmap" && l
    ? `<iframe class="gmap" src="https://maps.google.com/maps?q=${l.lat},${l.lng}&z=16&output=embed" loading="lazy" referrerpolicy="no-referrer-when-downgrade" title="${esc(t("where.gmaps"))}"></iframe>`
    : pts.length
      ? `<div class="map" id="map"></div>${scrHtml(pts)}<div class="mute" id="mapInfo" style="margin:6px 0">${ic("pointer")} ${t("where.tap")} · ${dot("on")} ${t("where.start")} · ${dot("bad")} ${t("where.last")}${tl.odd && tl.odd.length ? ` · <span style="color:#d97706">◌ ${t("where.oddL")} (${tl.odd.length})</span>` : ""}</div>
        <div id="mvTot">${journey.mvHtml(pts, sp, isToday, tl.live ? null : tl.t)}</div>`
      : nw && T.busy === trkDay ? `<p class="mute">${ic("refresh-cw")} ${t("hd.loadDay")}</p>` : nw && T.bad[trkDay] ? alertBox("warn", "triangle-alert", esc(T.bad[trkDay])) : viewPts.length ? `<div class="map" id="map"></div><p class="mute" style="margin:8px 0 0">${ic("info")} ${t("where.lastFix")}</p>` : emptyBox("map", t(isToday && !l ? "where.noLoc" : "where.noPts", ic("map-pin")));
  const mapCard = `<div class="card"><div class="row" style="margin-bottom:4px"><h2 class="sp" style="margin:0">${ic("map-pin")} ${t("where.h")}</h2><div id="days">${dayBtn("trk", { sel: trkDay, ...(nw ? { min: oldest, max: today } : { days: keys }), labels: kmL, metrics: mets, onPick: k => { trkDay = k; mv = null; if (nw) delete T.bad[k]; whereTab(b); } })}</div></div>
    ${mapSwitch}${mapBody}
    <div class="row" style="margin-top:12px;flex-wrap:nowrap"><div class="sp" style="min-width:0">${l ? `<b>${ic("pin")} ${t("where.lastH")}</b>${zNow ? ` <span class="tag ok">${esc(zNow)}</span>` : ""}<div class="mute">${ic("clock")} ${ago(l.t)} · ${t("acc", "~" + Math.round(l.acc))}</div>` : `<span class="mute">${t("where.noLoc")}</span>`}</div>
      ${l ? `<a class="btn rb" href="https://www.google.com/maps?q=${l.lat},${l.lng}" target="_blank" rel="noopener" aria-label="${esc(t("where.gmaps"))}" title="${esc(t("where.gmaps"))}">${ic("external-link")}</a>` : ""}</div>
    <div class="row" style="margin-top:12px;gap:8px"><button id="loc2" class="pri act sp" style="height:52px">${ic("map-pin")} ${t("where.locNew")}</button><button type="button" id="locFollow" class="${tl.followUntil > Date.now() && tl.followK === cur ? "bad" : ""}" style="height:52px;white-space:nowrap">${ic(tl.followUntil > Date.now() && tl.followK === cur ? "square" : "signal")} <span id="locFollowTxt">${tl.followUntil > Date.now() && tl.followK === cur ? t("where.followStop", Math.max(1, Math.ceil((tl.followUntil - Date.now()) / 1000)) + "s") : t("where.follow")}</span></button></div>${l ? `<a class="btn" style="width:100%;margin-top:8px;height:48px;display:flex;align-items:center;justify-content:center;gap:6px;white-space:nowrap;overflow:hidden" href="https://www.google.com/maps/dir/?api=1&destination=${l.lat},${l.lng}" target="_blank" rel="noopener">${ic("route")} ${t("where.dir")}</a>` : ""}<p class="mute" style="margin-bottom:0">${ic("refresh-cw")} ${t("where.auto")}</p></div>`;
  b.innerHTML = `<div class="g2 w"><div>${mapCard}</div><div>${pts.length ? `<div class="card"><h2>${ic("route")} ${t("jr.h")}</h2>${journey(pts, sp, home, isToday)}</div>` : ""}
    ${nw || all.length ? `<div class="card"><h2>${ic("map-pin")} ${t("pl.h")}</h2><div id="plc">${journey.plHtml()}</div></div>` : ""}
    ${S ? `<div id="rsx">${secGrp("", [S.lost, S.zone, S.trk])}</div>` : ""}</div></div>`;
  if ($("#wModeOsm")) $("#wModeOsm").onclick = () => { tl.mode = "osm"; mv = null; whereTab(b); };
  if ($("#wModeGm")) $("#wModeGm").onclick = () => { tl.mode = "gmap"; scrPlay(false); whereTab(b); };
  $("#loc2").onclick = () => act("loc2", () => cmd({ type: "locate" }, t("where.locating"), false).then(r => { if (r) locStart(); return r; }), askOf("locate"));
  if ($("#locFollow")) $("#locFollow").onclick = () => {
    const stop = () => { clearInterval(tl.followT); clearInterval(tl.followTick); tl.followUntil = 0; tl.followK = null; if (tab === "where" && $("#locFollow")) whereTab(b); };
    if (tl.followUntil > Date.now() && tl.followK === cur) return stop();
    stop();
    const k = cur;
    tl.followK = k;
    tl.followUntil = Date.now() + 120000;
    const ping = () => {
      if (tab !== "where" || cur !== k || Date.now() >= tl.followUntil) return stop();
      cmd({ type: "locate" }, "", false).then(r => { if (r) locStart(); }).catch(() => {});
    };
    const tick = () => {
      if (tab !== "where" || cur !== k || Date.now() >= tl.followUntil) return stop();
      const s = $("#locFollowTxt");
      if (s) s.textContent = t("where.followStop", Math.max(1, Math.ceil((tl.followUntil - Date.now()) / 1000)) + "s");
    };
    ping();
    tl.followT = setInterval(ping, 15000);
    tl.followTick = setInterval(tick, 1000);
    whereTab(b);
  };
  actPaint();
  if ($("#rsx")) rulesWire($("#rsx"), edit);
  dpBind(b); if ($("#plc")) journey.plWire($("#plc"));
  if (mode === "osm" && viewPts.length && $("#map")) {
    if (!mv) { mv = fitView(viewPts, $("#map").clientWidth || 340, 260); if (!pts.length) mv.z = 16; }
    drawMap(pts); mapCtl($("#map"), () => mv, () => drawMap(pts));
    if (pts.length) scrWire(); else scrPlay(false);
  } else scrPlay(false);
}
