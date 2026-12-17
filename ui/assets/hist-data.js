// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// ---- Saved history on the phone (docs/protocol.md "History storage"): the "Dữ liệu đã lưu" settings card (sizes, clear, export, import)
// and the Location tab's any-day calendar (LAN /track?summary=1 + ?day=, relay logday trk + tdays). One module object (hd): kid apps < 0.9.83 have
// no state.hist and keep the old 7-day behaviour.
const hd = {
  KS: ["log", "ev", "trk", "bat", "chat", "file", "shot"],   // every kind (clear); chat / file / shot need kid 0.9.84 (state.hist.b lists what the phone has)
  EK: ["log", "ev", "trk", "bat", "chat", "file"],           // what a backup holds: rows only, never the photo files (shot)
  has: k => !!(st && st.hist && st.hist.b && k in st.hist.b),
  f: null,    // card form state (per kid): c = clear kinds, e = export kinds, i = import kinds, days, from, to, fmt, file, head, busy, msg, pct
  td: null,   // Location tab (per kid): { k, days: {day: {n, km}}, pts: {day: [points]}, busy, bad: {day: msg}, at }
  new: () => !!(st && st.hist),
  F() {
    if (!hd.f || hd.f.k !== cur) { const all = ks => Object.fromEntries(ks.map(k => [k, 1])); hd.f = { k: cur, c: all(hd.KS), e: all(hd.EK), i: {}, days: 90, from: "", to: "", fmt: "json", file: null, head: null, busy: "", msg: "", pct: 0 }; }
    return hd.f;
  },
  sel: o => hd.KS.filter(k => o[k] && hd.has(k)),
  sum: o => hd.KS.reduce((a, k) => a + (+(o || {})[k] || 0), 0),
  // ---- Location tab ----
  T() { if (!hd.td || hd.td.k !== cur) hd.td = { k: cur, days: {}, pts: {}, busy: "", bad: {}, at: 0 }; return hd.td; },
  pts() { const T = hd.td; return T && T.k === cur ? [].concat(...Object.values(T.pts)) : []; },
  km: km => km.toLocaleString(lang, { maximumFractionDigits: km < 10 ? 1 : 0 }) + " km",
  // called by whereTab on every draw: loads the day summary (calendar badges) now and then, and the chosen day when it is not in the state
  where(day, redraw) {
    if (!hd.new()) return;
    const k = cur, T = hd.T(), yest = dkey(Date.now() - 864e5), alive = () => hd.td === T && cur === k, direct = !fxRelay(k);
    if (Date.now() - T.at > 300e3) {
      T.at = Date.now();
      (direct ? call(k, "/track?summary=1").then(j => j && j.days) : call(k, "/logday?day=" + dkey(Date.now())).then(j => j && j.logday && j.logday.tdays))
        .then(d => { if (d && alive()) { Object.assign(T.days, d); redraw(); } }).catch(() => {});
    }
    if (day >= yest || T.pts[day] || T.busy || T.bad[day]) return;
    T.busy = day; redraw();
    (async () => {
      if (direct) { const j = await call(k, "/track?day=" + day); return { trk: j.track || [] }; }
      const j0 = await call(k, "/logday", "POST", { day }), asked = +j0.asked || 0, fresh = x => x && (!asked || +x.at >= asked);
      let L = j0.logday;
      for (let i = 0; !fresh(L) && i < 25 && alive(); i++) { await new Promise(s => setTimeout(s, 3000)); L = (await call(k, "/logday?day=" + day).catch(() => ({}))).logday; }
      if (!fresh(L)) throw errOf("timeout", t("dv.old"));
      return L;
    })().then(L => { if (L.tdays) Object.assign(T.days, L.tdays); T.pts[day] = L.trk || []; })
      .catch(e => { T.bad[day] = e.message || String(e.raw || e); })
      .finally(() => { if (T.busy === day) T.busy = ""; if (alive()) redraw(); });
  },
  // ---- settings card ----
  chip() { const H = st.hist; return H ? [fxSize(hd.sum(H.b))] : null; },
  cks(g, only) {
    const f = hd.F();
    return `<div class="row" style="flex-wrap:wrap;gap:0 14px">${hd.KS.filter(k => hd.has(k) && (g !== "e" || hd.EK.includes(k)) && (!only || only.includes(k))).map(k => `<label style="display:inline-flex;gap:6px;align-items:center;min-height:44px"><input type="checkbox" data-hd="${g}.${k}" ${f[g][k] ? "checked" : ""}> ${t("hd.k." + k)}${g === "i" && f.head ? ` <span class="mute">(${(+f.head.n[k] || 0).toLocaleString(lang)})</span>` : ""}</label>`).join("")}</div>`;
  },
  inner() {
    const H = st.hist, f = hd.F(), busy = !!f.busy, dis = busy ? " disabled" : "";
    if (!H) return `<p class="mute">${t("hd.old")}</p>`;
    const old = H.oldest > 0 ? dkey(H.oldest) : "";
    const gpx = hd.sel(f.e).join() === "trk";
    return `<p class="mute">${t("hd.p")}</p>
      ${H.warn ? alertBox("warn", "triangle-alert", t("hd.warn", fxSize((H.free || 0) * 1048576)), "margin-bottom:10px") : ""}
      ${hd.KS.filter(hd.has).map(k => `<div class="row"><span class="sp">${t("hd.k." + k)}</span><span class="mute">${t("hd.rows", ((H.n || {})[k] || 0).toLocaleString(lang))} · ${fxSize((H.b || {})[k] || 0)}</span></div>`).join("")}
      <p class="mute" style="margin:8px 0 0">${ic("clock")} ${old ? t("hd.oldest", dm(old)) : t("hd.empty")} · ${ic("hard-drive")} ${t("hd.free", fxSize((H.free || 0) * 1048576), fxSize((H.total || 0) * 1048576))}</p>
      ${H.trim ? `<p class="mute" style="margin:6px 0 0">${ic("trash-2")} ${t("hd.trim", dtFull(H.trim.t), H.trim.from, H.trim.mb)}</p>` : ""}
      ${H.imp ? `<p class="mute" style="margin:6px 0 0">${ic("upload")} ${t("hd.imp", dtFull(H.imp.t), hd.sum(H.imp.add).toLocaleString(lang), H.imp.bad || 0)}</p>` : ""}
      <h3 style="margin:18px 0 4px">${ic("trash-2")} ${t("hd.clear")}</h3>
      <div class="row"><span>${t("hd.older")}</span><input type="number" inputmode="numeric" min="0" max="36500" style="width:6em" data-hd="days" value="${esc(f.days)}" aria-label="${esc(t("hd.older"))}"><span>${t("hd.days")}</span></div>
      ${hd.cks("c")}
      <button type="button" class="bad" data-hda="clear"${dis}>${ic("trash-2")} ${t("hd.clearBtn")}</button>
      <h3 style="margin:18px 0 4px">${ic("download")} ${t("hd.exp")}</h3>
      ${hd.cks("e")}
      <p class="mute" style="margin:0 0 6px">${t("hd.expNote")}</p>
      <div class="row" style="flex-wrap:wrap"><span>${t("hd.from")}</span>${dayBtn("hdf", { sel: f.from, min: old || "2020-01-01", max: dkey(Date.now()), onPick: k => { f.from = k; hd.paint(); } })}<span>${t("hd.to")}</span>${dayBtn("hdt", { sel: f.to, min: old || "2020-01-01", max: dkey(Date.now()), onPick: k => { f.to = k; hd.paint(); } })}${f.from || f.to ? `<button type="button" class="sm" data-hda="all">${t("hd.all")}</button>` : `<span class="mute">${t("hd.all")}</span>`}</div>
      <div class="row" style="margin-top:8px"><select data-hd="fmt" aria-label="${esc(t("hd.fmt"))}"><option value="json"${gpx && f.fmt === "gpx" ? "" : " selected"}>${t("hd.fmtJson")}</option>${gpx ? `<option value="gpx"${f.fmt === "gpx" ? " selected" : ""}>GPX</option>` : ""}</select>
        <button type="button" class="pri" data-hda="exp"${dis}>${ic("download")} ${t("hd.expBtn")}</button></div>
      <h3 style="margin:18px 0 4px">${ic("upload")} ${t("hd.impH")}</h3>
      <p class="mute" style="margin:0 0 6px">${t("hd.impP")}</p>
      ${f.head ? `<p class="mute" style="margin:0">${ic("download")} ${esc(f.file.name)} · ${fxSize(f.file.size)}${f.head.to ? " · " + dm(dkey(f.head.from)) + " - " + dm(dkey(f.head.to)) : ""}</p>${hd.cks("i", f.head.kinds)}` : ""}
      <div class="row"><button type="button" data-hda="pick"${dis}>${ic("upload")} ${f.head ? t("hd.other") : t("hd.pick")}</button>${f.head ? `<button type="button" class="pri" data-hda="imp"${dis}>${ic("upload")} ${t("hd.impBtn")}</button>` : ""}</div>
      <input type="file" id="hdFile" accept=".json,application/json" hidden>
      ${busy ? `<div class="mute" style="margin-top:8px">${ic("refresh-cw")} ${esc(f.msg)}${f.pct ? " " + Math.round(f.pct * 100) + " %" : ""}</div>` : f.msg ? `<div class="mute" style="margin-top:8px" role="status">${esc(f.msg)}</div>` : ""}`;
  },
  paint() { const b = $("#hdBox"); if (b && hd.f && hd.f.k === cur) { b.innerHTML = hd.inner(); dpBind(b); } },
  all() { const f = hd.F(); f.from = f.to = ""; hd.paint(); },
  card() { return secP("s-hist", "hard-drive", t("hd.h"), t("sd.hist"), hd.chip(), `<div id="hdBox">${hd.inner()}</div>`); },
  bind() {
    const b = $("#hdBox"); if (!b) return; dpBind(b);
    const set = e => {
      const x = e.target.closest("[data-hd]"); if (!x) return; const f = hd.F(), [g, k] = x.dataset.hd.split(".");
      if (k) { f[g][k] = x.checked ? 1 : 0; if (g === "e") hd.paint(); } else f[g] = x.value;
    };
    b.onchange = e => { set(e); if (e.target.id === "hdFile" && e.target.files[0]) hd.load(e.target.files[0]); };
    b.oninput = e => { if (e.target.dataset.hd === "days") hd.F().days = e.target.value; };
    b.onclick = e => {
      const x = e.target.closest("[data-hda]"); if (!x) return;
      const a = x.dataset.hda; if (a === "pick") { const i = $("#hdFile"); i.value = ""; i.click(); } else hd[a]();
    };
  },
  // ---- actions ----
  clear() {
    const f = hd.F(), ks = hd.sel(f.c), n = Math.round(+f.days);
    if (!ks.length) return toast("warn|" + t("hd.nokind"));
    if (!(n >= 0 && n <= 36500)) return toast("warn|" + t("hd.badDays"));
    const names = ks.map(k => t("hd.k." + k)).join(", ");
    cmd({ type: "histClear", days: n, kinds: ks }, t("hd.cleared"), [n ? t("hd.askClear", n, names) : t("hd.askAll", names), t("hd.clearBtn"), true]).then(r => { if (r) [3000, 12000].forEach(ms => setTimeout(refresh, ms)); });
  },
  // pieces of a download -> the parent app's Downloads bridge, or a browser save
  async out(name, gen) {
    const sink = fxSink(name), parts = [];
    try { for await (const u of gen) { if (sink) await sink.put(u); else parts.push(u); } if (sink) await sink.end(true); }
    catch (e) { if (sink) sink.end(false); throw e; }
    if (!sink) fxSave(new Blob(parts), name);
  },
  async exp() {
    const f = hd.F(), k = cur, ks = hd.sel(f.e);
    if (f.busy) return;
    if (!ks.length) return toast("warn|" + t("hd.nokind"));
    const fmt = ks.join() === "trk" && f.fmt === "gpx" ? "gpx" : "json", name = "kidguard-history-" + dkey(Date.now()) + "." + fmt;
    const from = f.from ? new Date(f.from + "T00:00:00").getTime() : 0, to = f.to ? new Date(f.to + "T00:00:00").getTime() + 864e5 : 0;
    Object.assign(f, { busy: "exp", msg: t("hd.working"), pct: 0 }); hd.paint();
    try {
      if (!fxRelay(k)) {
        const q = new URLSearchParams({ kinds: ks.join(","), fmt }); if (from) q.set("from", from); if (to) q.set("to", to);
        const r = await fetch(fxRelay.base(k) + "/histexport?" + q, { headers: fxHdr(k) }).catch(() => { throw errOf("net"); });
        if (!r.ok) throw errOf((await r.json().catch(() => ({}))).error || "HTTP " + r.status);
        await hd.out(name, (async function* () { const rd = r.body.getReader(); for (;;) { const { done, value } = await rd.read(); if (done) return; yield value; } })());
      } else {
        const fid = fxHex(), c = { type: "histExport", fid, kinds: ks, fmt }; if (from) c.from = from; if (to) c.to = to;
        const rr = await call(k, "/cmd", "POST", c);
        if (rr && rr.result && !["ok", "queued"].includes(rr.result)) throw errOf(rr.result);
        f.msg = t("hd.wait"); hd.paint();
        let meta = null; const end = Date.now() + 4 * 60e3;
        while (!meta) {
          await new Promise(s => setTimeout(s, 3000));
          if (Date.now() > end) throw errOf("timeout", t("hd.noFile"));
          meta = ((await call(k, "/file?to=parent").catch(() => ({}))).files || []).find(x => x.fid === fid && x.done) || null;
        }
        await hd.out(name, (async function* () {
          for (let i = 0; i < meta.n; i++) {
            const r = await fetch(fxRelay.base(k) + `/file?fid=${fid}&i=${i}`, { headers: fxHdr(k) }).catch(() => { throw errOf("net"); });
            if (!r.ok) throw errOf("HTTP " + r.status);
            f.pct = (i + 1) / meta.n; hd.paint(); yield new Uint8Array(await r.arrayBuffer());
          }
        })());
        fetch(fxRelay.base(k) + "/file?fid=" + fid, { method: "DELETE", headers: fxHdr(k) }).catch(() => {});
      }
      f.msg = t("hd.saved", name);
    } catch (e) { f.msg = hd.err(e); }
    f.busy = ""; f.pct = 0; hd.paint();
  },
  err: e => tc("hd.e.", (e && e.raw) || "", (e && (e.message || e.raw)) || t("fx.e.failed")),
  // the first 4 KB of a backup (header before "tables") tell which kinds and how many rows it holds, before anything is uploaded
  async load(file) {
    const f = hd.F(); Object.assign(f, { file: null, head: null, i: {}, msg: "" });
    try {
      const txt = await file.slice(0, 4096).text(), at = txt.indexOf('"tables"');
      const h = at > 0 ? JSON.parse(txt.slice(0, at).replace(/[,\s]+$/, "") + "}") : null;
      if (!h || h.app !== "kidguard-hist" || h.v !== 1 || !Array.isArray(h.kinds)) throw 0;
      const kinds = hd.KS.filter(k => h.kinds.includes(k));
      f.file = file; f.head = { kinds, n: h.n || {}, from: +h.from || 0, to: +h.to || 0 }; f.i = Object.fromEntries(kinds.map(k => [k, 1]));
    } catch { f.msg = t("hd.badFile"); }
    hd.paint();
  },
  async imp() {
    const f = hd.F(), k = cur, ks = hd.sel(f.i), file = f.file;
    if (f.busy || !file) return;
    if (!ks.length) return toast("warn|" + t("hd.nokind"));
    const job = { kid: k, abort: null };
    Object.assign(f, { busy: "imp", msg: t("hd.sending"), pct: 0 }); hd.paint();
    try {
      if (!fxRelay(k)) {
        const j = await fxXhr(job, "PUT", fxRelay.base(k) + "/histimport?kinds=" + ks.join(","), file, n => { f.pct = n / Math.max(1, file.size); hd.paint(); });
        f.msg = t(j.error ? "hd.impPart" : "hd.impOk", hd.sum(j.added).toLocaleString(lang), j.bad || 0);
      } else {
        if (file.size > FX.relay) throw errOf("relayBig", t("fx.e.relayBig", fxSize(FX.relay)));
        const fid = fxHex(), n = Math.max(1, Math.ceil(file.size / FX.chunk)), name = ks.length === f.head.kinds.length ? "kidguard-history.json" : "kidguard-history." + ks.join("+") + ".json";
        try {
          for (let i = 0; i < n; i++) {
            const q = `?fid=${fid}&i=${i}&n=${n}&to=kid&size=${file.size}&name=${encodeURIComponent(name)}`;
            for (let a = 0; ; a++) {   // a dropped chunk is sent again (same fid), as fxUp does
              try { await fxXhr(job, "POST", fxRelay.base(k) + "/file" + q, file.slice(i * FX.chunk, (i + 1) * FX.chunk), b => { f.pct = (i * FX.chunk + b) / Math.max(1, file.size); hd.paint(); }); break; }
              catch (e) { if (a >= 2 || !(e.raw === "net" || e.raw === "offline" || /^HTTP 5/.test(e.raw || ""))) throw e; await new Promise(s => setTimeout(s, 3000 * (a + 1))); }
            }
          }
        } catch (e) { fetch(fxRelay.base(k) + "/file?fid=" + fid, { method: "DELETE", headers: fxHdr(k) }).catch(() => {}); throw e; }
        f.msg = t("hd.impRelay");
      }
      Object.assign(f, { file: null, head: null, i: {} });
      [3000, 12000, 40000].forEach(ms => setTimeout(refresh, ms));
    } catch (e) { f.msg = hd.err(e); }
    f.busy = ""; f.pct = 0; hd.paint();
  },
};
