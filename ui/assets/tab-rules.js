// KidGuard parent page, part of ui/index.html (classic script, shared globals, load order = the <script> tags there).
// warning under a time range (bedtime / schedule) that would never block anything
function timeWarn(x, on, sch) {
  if (!on) return "";
  const m = [];
  if (!x.start || !x.end) m.push(t("tw.missing"));
  else if (x.start === x.end) m.push(t("tw.same"));
  if (sch && !(x.days || []).length) m.push(t("tw.noDays"));
  return m.map(w => alertBox("warn", "triangle-alert", w, "margin-top:8px")).join("");
}
// ---- v0.9.7 wind-down + messages on the kid's phone (rules tab) ----
function windChip(r) {
  const w = r.windDown, ws = st && st.windDown, bad = !r.bedtime.on || (ws && (ws.perm === false || ws.err)) || !!(w.gray && st && st.grayErr);
  if (!w.gray && !w.nudge) return [t("off")];
  return [t("on") + " · " + [w.gray && t("chip.gray"), w.nudge && t("chip.nudge")].filter(Boolean).join(", "), bad ? "warn" : "ok"];
}
function windStatus(r) {   // idle / active / failure / conflict, below the controls
  const w = r.windDown, ws = st && st.windDown, saved = st && st.rules && st.rules.windDown, out = [];
  const al = (k, i, m) => `<div class="alert ${k}" style="margin-top:8px">${ic(i)} ${m}</div>`;
  if ((w.gray || w.nudge) && !r.bedtime.on) out.push(al("warn", "triangle-alert", t("wd.needBed")));
  if (w.gray && ws && ws.perm === false) out.push(al("warn", "triangle-alert", t("wd.perm")));
  else if (w.gray && ws && ws.err) out.push(al("warn", "triangle-alert", t("wd.fail", esc(ws.err))));
  if (w.gray && st && st.grayErr) out.push(al("warn", "triangle-alert", t("wd.grayErr", esc(st.grayErr))));
  if (saved && (saved.gray !== w.gray || +saved.min !== +w.min || saved.nudge !== w.nudge)) out.push(`<p class="mute">${ic("hourglass")} ${t("wd.unsaved")}</p>`);
  else if (w.gray && r.bedtime.on && ws) {
    const s = String(r.bedtime.start || "21:30").split(":").map(Number), m = ((s[0] * 60 + s[1] - w.min) % 1440 + 1440) % 1440;
    out.push(ws.gray ? `<p>${tagEl("ok", "moon", t("wd.nowOn"))}</p>` : `<p class="mute">${ic("clock")} ${t("wd.wait", String(Math.floor(m / 60)).padStart(2, "0") + ":" + String(m % 60).padStart(2, "0"))}</p>`);
  }
  return out.join("");
}
function windBody(r) {
  const w = r.windDown;
  return `    <label class="row"><input type="checkbox" id="f-wg" ${w.gray ? "checked" : ""}><span class="sp">${ic("moon")} ${t("wd.gray")}</span></label>
    <label class="row" style="margin-top:8px">${t("wd.lead")} <select id="f-wm" ${w.gray ? "" : "disabled"}>${WD_STEPS.map(n => `<option value="${n}" ${w.min === n ? "selected" : ""}>${n ? t("wd.leadN", n) : t("wd.at")}</option>`).join("")}</select></label>
    <label class="row" style="margin-top:8px"><input type="checkbox" id="f-wn" ${w.nudge ? "checked" : ""}><span class="sp">${ic("bell")} ${t("wd.nudge")}</span></label>
    <div id="wdS">${windStatus(r)}</div>
    <p class="mute">${ic("lightbulb")} ${t("wd.tip")}</p>`;
}
const lockPrev = r => [r.lockInfo.msg, r.lockInfo.contact].map(s => s.replace(/\s+/g, " ").trim()).filter(Boolean).join(" · ");
function kindStatus(r) {
  const p = lockPrev(r), basic = isBasic();
  return (p ? `<p class="mute">${ic("eye")} ${t("kn.preview", esc(p))}</p>` : `<p class="mute">${t("kn.noLock")}</p>`) + (basic ? `<p class="mute keep">${ic("lock")} ${t("kn.basic")}</p>` : "");
}
function kindBody(r) {
  return `    <b>${ic("lock")} ${t("kn.lock")}</b>
    <div class="row" style="margin-top:8px"><input class="sp" id="f-lm" maxlength="60" autocomplete="off" placeholder="${esc(t("kn.msgPh"))}" aria-label="${esc(t("kn.msg"))}" value="${esc(r.lockInfo.msg)}"></div>
    <div class="row" style="margin-top:8px"><input class="sp" id="f-lc" maxlength="60" autocomplete="off" inputmode="text" placeholder="${esc(t("kn.contactPh"))}" aria-label="${esc(t("kn.contact"))}" value="${esc(r.lockInfo.contact)}"></div>
    <div id="knS">${kindStatus(r)}</div>
    <label for="f-bnote" style="display:block;margin-top:12px"><b>${ic("notebook-pen")} ${t("kn.note")}</b></label>
    <input id="f-bnote" maxlength="120" autocomplete="off" placeholder="${esc(t("kn.notePh"))}" style="width:100%;margin-top:8px" value="${esc(r.blockNote)}">
    <p class="mute">${t("kn.noteDef")}</p>
    <p class="mute">${ic("lightbulb")} ${t("kn.tip")}</p>`;
}
function wireComfort(b, r) {
  const $ = s => b.querySelector(s) || document.createElement("i");
  const ws = () => { const e = $("#wdS"); if (e) e.innerHTML = windStatus(r); };
  $("#f-wg").onchange = e => { r.windDown.gray = e.target.checked; $("#f-wm").disabled = !e.target.checked; ws(); changed(); };
  $("#f-wm").onchange = e => { r.windDown.min = +e.target.value; ws(); changed(); };
  $("#f-wn").onchange = e => { r.windDown.nudge = e.target.checked; ws(); changed(); };
  $("#f-bed").addEventListener("change", ws);
  const ks = () => { const e = $("#knS"); if (e) e.innerHTML = kindStatus(r); };
  $("#f-lm").oninput = e => { r.lockInfo.msg = e.target.value.slice(0, 60); ks(); changed(); };
  $("#f-lc").oninput = e => { r.lockInfo.contact = e.target.value.slice(0, 60); ks(); changed(); };
  $("#f-bnote").oninput = e => { r.blockNote = e.target.value.slice(0, 120); changed(); };
}

// one-line status chip per rules section: [text, tone] (tone: ok = active, warn = active but has a problem)
function ruleChips(r) {
  const on = (x, w) => [t("on") + (x ? " · " + x : ""), w ? "warn" : "ok"], off = [t("off")], none = [t("chip.none")];
  const hm = s => esc(s || "?"), basic = isBasic();
  let noEnf = false;
  const dns = DNS().find(d => d[0] === r.safeDns);
  const schOn = r.schedules.filter(x => x.on), more = [r.blockNew || r.noInstall, r.lockLocation, r.noAirplane].filter(Boolean).length;
  return {
    tpl: [t("chip.nTpl", allTpl().length)],
    daily: r.dailySaved ? [t("daily.paused"), "warn"] : r.dailyByDay.length ? on(t("daily.by")) : r.dailyMin ? on(t("chip.perDay", fmt(r.dailyMin * 60000))) : off,
    grp: r.groups.length ? [t("chip.nGrp", r.groups.length), r.groups.some(g => !(g.pkgs || []).length) ? "warn" : "ok"] : none,
    totp: st.totpOn === undefined ? null : st.totpOn ? on() : off,
    chore: r.chores.length ? [t("chip.nChore", r.chores.length), "ok"] : none,
    bed: r.bedtime.on ? (r.bedByDay.length ? on(t("bed.by")) : on(hm(r.bedtime.start) + "–" + hm(r.bedtime.end), !!timeWarn(r.bedtime, true))) : off,
    lost: r.lostOn ? [t("lost.chipOn"), "bad"] : off,
    sch: schOn.length ? [t("chip.nSch", schOn.length), schOn.some(x => timeWarn(x, true, true)) ? "warn" : "ok"] : r.schedules.length ? off : none,
    zone: r.zones.length ? [t("chip.nZone", r.zones.length), "ok"] : none,
    trk: r.trackMin ? (st.locationOn === false ? [t("chip.locOff"), "warn"] : on(t("chip.every", fmt(r.trackMin * 60000)), !canFeat("location"))) : off,
    more: more ? (noEnf = basic || st.owner === false || (r.blockNew && !r.noInstall && !canFeat("block")) || (r.lockLocation && !canFeat("lockLocation")), on(more + "/3" + (noEnf ? " · " + t("chip.noEnf") : ""), noEnf)) : off,
    dns: r.safeDns && st.dnsError ? [t("chip.dnsErr"), "bad"] : r.safeDns && st.dnsPausedUntil > Date.now() ? [t("chip.pausedTo", hhmm(st.dnsPausedUntil)), "warn"] : r.safeDns || r.noVpn ? on(esc((dns ? dns[1] : r.safeDns) || t("dns.novpn.short")), r.safeDns && !r.noVpn ? basic && !canFeat("dns") : basic) : off,
    web: r.noIncognito || (r.webBlock || []).length ? on((r.webBlock || []).includes("*") ? t("web.only") : (r.webBlock || []).length ? t("chip.nWeb", r.webBlock.length) : t("web.inc.short"), basic || webLeaks(r).length > 0) : off,
    anti: r.noDebug ? (noEnf = basic || st.owner === false || !canFeat("noUninstall"), on(noEnf ? t("chip.noEnf") : undefined, noEnf)) : off,
    calls: callsChip(r),
    wind: windChip(r),
    home: r.launcher.on ? on(t({ be: "hm.sBe", teen: "hm.sTeen", gon: "hm.sGon" }[r.launcher.style] || "hm.sAuto"), basic || !!(st.launcher && st.launcher.err)) : off,
    kind: (n => n.length ? [n.join(" · "), "ok"] : off)([(r.lockInfo.msg || r.lockInfo.contact) && t("chip.lock"), r.blockNote && t("chip.note")].filter(Boolean)),
  };
}
// Rules: one list, two groups under a small heading (time / blocking & safety; sub-tabs hid half the features, owner 2026-11-13). Zones + location log live in the "Vị trí" tab, the Authenticator in
// "Cài đặt"; the same section HTML (ruleSecs) and wiring (rulesWire) serve all three, wiring only what is on screen.
// 17 small sections -> 8 rows (owner 2026-11-15 "too many top-level items"): related ones share one sub-screen (secMix), each part keeps its chip + gate
const RSEG = { time: ["day", "grp", "sch", "night"], safe: ["net", "block", "bank", "calls", "kid"] };
const ruleRows = S => ({
  day: secMix("r-day", "timer", t("mx.day"), t("mx.dayD"), [S.daily, S.chore]), grp: S.grp, sch: S.sch,
  night: secMix("r-night", "moon", t("bed.h"), t("mx.nightD"), [S.bed, S.wind]),
  net: secMix("r-net", "shield", t("mx.net"), t("mx.netD"), [S.dns, S.web]),
  block: secMix("r-block", "construction", t("mx.block"), t("mx.blockD"), [S.more, S.anti]), bank: S.bank, calls: S.calls,
  kid: secMix("r-kid", "house", t("hm.h"), t("mx.homeD"), [S.home, S.kind, S.notes]),
});
// v0.9.9 kid launcher: the phone answers with state.launcher {on, home, err, style, locked, pages}
function homeStatus(r) {
  const L = st.launcher;
  if (!r.launcher.on && !(L && L.on)) return "";
  const [k, w] = !L ? ["hm.stOld", 1] : L.err === "not owner" && !isBasic() ? ["hm.stNoOwner", 1] : L.err === "not owner" && L.home !== "dev.kidguard" ? ["hm.stHome", 1] : L.err === "crash" ? ["hm.stCrash", 1] : L.err === "home" ? ["hm.stHome", 1]
    : L.safeUntil > Date.now() ? ["hm.stSafe", 1] : L.on && r.launcher.on ? ["hm.stOn", 0] : ["hm.stWait", 0];
  const why = k === "hm.stSafe" ? t("hm.stSafeTo", hhmm(L.safeUntil)) : k === "hm.stWait" && Date.now() - lastSeen() > 120000 ? t("save.lastSeen", ago(lastSeen())) : "";
  return `<p class="${w ? "" : "mute"}" id="hmSt">${ic(w ? "triangle-alert" : k === "hm.stOn" ? "circle-check" : "loader")} ${t(k)}${why ? " · " + why : ""}</p>`;
}
// the kid's own notes marked "Bố mẹ xem được" on their phone (state.notes, newest first); read-only here
function kidNotes() {
  const n = Array.isArray(st.notes) ? st.notes.filter(x => x && typeof x.text === "string" && !x.by) : [];
  if (!n.length) return "";
  return `<div style="margin-top:10px"><b>${ic("notebook-pen")} ${t("hm.kidNotes")}</b>${n.slice(0, 20).map(x =>
    `<p style="margin:6px 0 0;white-space:pre-wrap;overflow-wrap:anywhere">${esc(x.text)}<br><span class="mute">${esc(dtFull(+x.t || 0))}</span></p>`).join("")}</div>`;
}
// one launcher switch: short title (bold) + 1-2 sentence hint under it (owner 2026-11-16: "title short, desc 2-3 sentences")
const hmOpt = (id, on, icn, k) => `<label class="row" style="margin-top:12px;align-items:flex-start;flex-wrap:nowrap"><input type="checkbox" id="${id}" ${on ? "checked" : ""}><span class="sp"><b>${ic(icn)} ${t(k)}</b><br><span class="mute">${t(k + "Hint")}</span></span></label>`;
function homeBody(r) {
  const L = r.launcher, opt = (v, k) => `<option value="${v}" ${L.style === v ? "selected" : ""}>${t(k)}</option>`;
  return `    <label class="row"><input type="checkbox" id="f-hm" ${L.on ? "checked" : ""}><span class="sp">${ic("house")} ${t("hm.on")}</span></label>
    <label class="row" style="margin-top:8px">${t("hm.style")} <select id="f-hms" aria-label="${esc(t("hm.style"))}">${opt("", "hm.sAuto")}${opt("be", "hm.sBe")}${opt("teen", "hm.sTeen")}${opt("gon", "hm.sGon")}</select></label>
    ${hmOpt("f-hmset", L.settings, "settings", "hm.settings")}
    ${hmOpt("f-hmn", L.notes, "message-square", "hm.notes")}
    ${hmOpt("f-hmlock", L.lockCustom, "lock", "hm.lock")}
    ${hmOpt("f-hmshade", L.shade, "bell-off", "hm.shade")}
    ${homeStatus(r)}${kidNotes()}
    <p class="mute">${ic("lightbulb")} ${t("hm.tip")}</p>${isBasic() ? `<p class="mute keep">${ic("info")} ${t("hm.basic")}</p>` : ""}`;
}
// bedtime: one window every night, or one per night (rules.bedByDay: Mon..Sun = the night STARTING that day, "HH:mm-HH:mm" or "")
// lost mode (0.9.16, docs/protocol.md "Lost mode"): rules lostOn / lostMsg / lostPhone; the phone does the rest
function lostBody(r) {
  return `    <label class="row"><input type="checkbox" id="f-lost" ${r.lostOn ? "checked" : ""}><span class="sp">${ic("siren")} <b>${t("lost.on")}</b></span></label>
    <p class="${r.lostOn ? "" : "mute"}">${r.lostOn ? ic("triangle-alert") + " " + t("lost.stOn") : t("lost.offP")}</p>
    <label class="row" style="margin-top:6px"><input type="checkbox" id="f-lostL" ${r.lostLock ? "checked" : ""}><span class="sp">${ic("lock")} ${t("lost.lock")}</span></label>
    <label class="row"><input type="checkbox" id="f-lostR" ${r.lostRing ? "checked" : ""}><span class="sp">${ic("bell")} ${t("lost.ring")}</span></label>
    <p class="mute" style="margin-top:2px">${ic("map-pin")} ${t("lost.locAlways")}</p>
    <label for="f-lostm" style="display:block;margin-top:10px">${t("lost.msg")}</label>
    <input id="f-lostm" maxlength="200" autocomplete="off" placeholder="${esc(t("lost.msgPh"))}" style="width:100%;margin-top:6px" value="${esc(r.lostMsg)}">
    <label for="f-lostp" style="display:block;margin-top:10px">${t("lost.phone")}</label>
    <input id="f-lostp" type="tel" inputmode="tel" maxlength="20" autocomplete="off" placeholder="${esc(t("lost.phonePh"))}" style="width:100%;margin-top:6px" value="${esc(r.lostPhone)}">
    <p class="mute">${ic("lightbulb")} ${t("lost.tip")}</p>`;
}
function bedBody(r) {
  const by = r.bedByDay.length === 7, wdl = t("wdl");
  const rows = by ? `<div style="margin-top:8px">${r.bedByDay.map((v, i) => { const [a, b] = v.split("-"), on = !!v;
    return `<div class="row bn" data-bn="${i}" style="margin-top:6px"><label class="row bnl"><input type="checkbox" data-bnon="${i}" ${on ? "checked" : ""} aria-label="${esc(t("bed.nightOn", wdl[i]))}"> ${esc(wdl[i])}</label>
      <span class="row tm">${on ? `<input type="time" data-bns="${i}" aria-label="${esc(t("start") + " " + wdl[i])}" value="${esc(a)}"> – <input type="time" data-bne="${i}" aria-label="${esc(t("end") + " " + wdl[i])}" value="${esc(b)}">` : `<span class="mute">${t("bed.noNight")}</span>`}</span></div>`; }).join("")}</div>
    <p class="mute">${t("bed.byTip")}</p>` : "";
  return `    <label class="row"><input type="checkbox" id="f-bed" ${r.bedtime.on ? "checked" : ""}> ${ic("moon")} ${t("on")}</label>
    <div class="row" style="margin-top:8px"><select id="f-bmode" aria-label="${esc(t("bed.h"))}"><option value="same" ${by ? "" : "selected"}>${t("bed.same")}</option><option value="by" ${by ? "selected" : ""}>${t("bed.by")}</option></select>
    ${by ? "" : `<span class="sp"></span><span class="row tm">${t("from")} <input type="time" id="f-bs" aria-label="${esc(t("start"))}" value="${esc(r.bedtime.start)}"> ${t("to")} <input type="time" id="f-be" aria-label="${esc(t("end"))}" value="${esc(r.bedtime.end)}"></span>`}</div>
    ${rows}
    <div id="bedW">${by ? "" : timeWarn(r.bedtime, r.bedtime.on)}</div>
    <label class="row" style="margin-top:10px"><input type="checkbox" id="f-om" ${r.oneMore ? "checked" : ""}><span class="sp">${ic("clock")} ${t("om.on")}<br><span class="mute">${t("om.hint")}</span></span></label>`;
}
function ruleSecs(r) {
  const C = ruleChips(r);
  return {
    daily: secP("r-daily", "timer", t("daily.h"), t("sd.daily"), C.daily, (r.dailySaved || r.dailyMin || r.dailyByDay.length
      ? `    <label class="row"><input type="checkbox" id="f-don" ${r.dailySaved ? "" : "checked"}> ${ic("timer")} ${t("on")}</label>` : "")
      + (r.dailySaved ? `    <p class="mute">${ic("pause")} ${t("daily.pausedP", esc(r.dailySaved.byDay.length === 7 ? t("daily.by") : fmt(r.dailySaved.min * 60000)))}</p>` : `    <div class="row"><select id="f-dmode" aria-label="${esc(t("daily.h"))}"><option value="same" ${r.dailyByDay.length ? "" : "selected"}>${t("daily.same")}</option><option value="by" ${r.dailyByDay.length ? "selected" : ""}>${t("daily.by")}</option></select></div>
    ${r.dailyByDay.length ? `<div class="grid" style="margin-top:8px">${t("wdl").map((n, i) => `<label class="mute">${t("daily.dayLbl", n)}<input type="number" min="0" max="1440" step="15" inputmode="numeric" data-d="${i}" id="f-d${i}" value="${+r.dailyByDay[i] || 0}" style="width:100%"></label>`).join("")}</div>`
    : `<div class="row" style="margin-top:8px"><select id="f-daily" aria-label="${esc(t("daily.h"))}">${[0, 30, 60, 90, 120, 150, 180, 240, 300].map(n => `<option value="${n}" ${r.dailyMin === n ? "selected" : ""}>${n ? fmt(n * 60000) : t("noLimitC")}</option>`).join("")}
    ${[0, 30, 60, 90, 120, 150, 180, 240, 300].includes(r.dailyMin) ? "" : `<option selected value="${r.dailyMin}">${fmt(r.dailyMin * 60000)}</option>`}</select></div>`}
    <p class="mute">${ic("lightbulb")} ${t("daily.tip")}</p>`)),
    grp: secP("r-grp", "layout-grid", t("grp.h"), t("sd.grp"), C.grp, `    ${r.groups.map((g, i) => { const h = (g.hours || [])[0], have = new Set(g.pkgs || []), list = (st.apps || []).map(a => [a.pkg, a.label]).concat((g.pkgs || []).filter(p => !(st.apps || []).some(a => a.pkg === p)).map(p => [p, p]));
      return `<div class="sch" data-g="${i}"><div class="row"><input class="sp" id="f-gn${i}" maxlength="40" placeholder="${esc(t("grp.namePh"))}" aria-label="${esc(t("grp.name"))}" value="${esc(g.name)}"><button class="bad" data-gdel="${i}" aria-label="${esc(t("grp.del"))}">${ic("trash-2")}</button></div>
      <label class="row" style="margin-top:8px">${t("grp.max")} <input type="number" id="f-gm${i}" min="0" max="1440" step="15" inputmode="numeric" style="width:5.5em" value="${+g.min || 0}"> ${t("minPerDay")} <span class="mute">${t("zeroNoLim")}</span></label>
      <label class="row" style="margin-top:8px"><input type="checkbox" id="g-hon${i}" ${h ? "checked" : ""}><span class="sp">${ic("clock")} ${t("grp.hours")}</span></label>
      ${h ? `${chipRow(t("wd").map((n, d) => chipBtn(`data-gday="${d + 1}"`, n, (h.days || []).includes(d + 1))), { style: "margin:8px 0" })}
      <span class="row tm">${t("from")} <input type="time" id="f-gs${i}" aria-label="${esc(t("start"))}" value="${esc(h.start)}"> ${t("to")} <input type="time" id="f-ge${i}" aria-label="${esc(t("end"))}" value="${esc(h.end)}"></span>${g.hours.length > 1 ? `<p class="mute">${t("grp.moreHours", g.hours.length - 1)}</p>` : ""}` : ""}
      <details data-gopen="${esc(g.id)}" ${gOpen.has(g.id) || !have.size ? "open" : ""} style="margin-top:8px"><summary>${grpSum(have.size)}</summary>
      <div style="max-height:260px;overflow:auto;margin-top:6px">${list.map(([p, l]) => `<label class="row"><input type="checkbox" data-gp="${esc(p)}" ${have.has(p) ? "checked" : ""}><span class="sp">${esc(l)}</span></label>`).join("") || `<p class="mute">${t("grp.noList")}</p>`}</div></details>
      ${have.size ? "" : `<p class="mute">${ic("triangle-alert")} ${t("grp.empty")}</p>`}</div>`; }).join("") || `<p class="mute">${ic("inbox")} ${t("grp.none")}</p>`}
    <button id="addGroup" ${r.groups.length >= 10 ? "disabled" : ""}>${ic("plus")} ${t("grp.add")}</button>
    <p class="mute">${ic("lightbulb")} ${t("grp.tip")}</p>`),
    totp: secP("r-totp", "key-round", t("totp.h"), t("sd.totp"), C.totp, `    ${st.totpOn === undefined ? `<p class="mute">${ic("triangle-alert")} ${t("totp.old")}</p>` : st.totpOn
      ? `<p>${ic("circle-check")} ${t("totp.onP")}${st.unlockUntil > Date.now() ? " " + t("totp.until", hhmm(st.unlockUntil)) : ""}</p>
        <div class="row"><button class="sp" id="totpNew">${ic("refresh-cw")} ${t("totp.new")}</button><button class="bad" id="totpOff">${ic("x")} ${t("turnOff")}</button></div>`
      : `<p class="mute">${t("totp.offP")}</p><button class="pri" id="totpNew">${ic("key-round")} ${t("totp.enable")}</button>`}
    <label class="row" style="margin-top:10px">${t("totp.each")} <select id="f-um">${[15, 30, 60, 120].map(n => `<option value="${n}" ${+r.unlockMin === n ? "selected" : ""}>${fmt(n * 60000)}</option>`).join("")}</select></label>
    <div id="totpOut">${totpShown && totpShown.k === cur ? totpHtml(totpShown) : ""}</div>
    <p class="mute">${ic("lightbulb")} ${t("totp.tip")}</p>`),
    chore: secP("r-chore", "star", t("chore.h"), t("sd.chore"), C.chore, `    ${r.chores.map((c, i) => `<div class="app" data-c="${i}"><input class="sp" id="f-cn${i}" data-f="name" maxlength="40" placeholder="${esc(t("chore.namePh"))}" aria-label="${esc(t("chore.name"))}" value="${esc(c.name)}"><label class="row">+<input type="number" id="f-cm${i}" data-f="min" min="5" max="120" step="5" inputmode="numeric" aria-label="${esc(t("minutes"))}" style="width:5.5em" value="${+c.min || 20}"> ${t("minShort")}</label><button class="bad" data-cdel="${i}" aria-label="${esc(t("chore.del"))}">${ic("trash-2")}</button></div>`).join("") || `<p class="mute">${ic("inbox")} ${t("chore.none")}</p>`}
    <button id="addChore" ${r.chores.length >= 20 ? "disabled" : ""}>${ic("plus")} ${t("chore.add")}</button>
    <p class="mute">${ic("lightbulb")} ${t("chore.tip")}</p>`),
    bed: secP("r-bed", "moon", t("bed.h"), t("sd.bed"), C.bed, bedBody(r)),
    lost: secP("r-lost", "siren", t("lost.h"), t("sd.lost"), C.lost, lostBody(r)),
    wind: secP("r-wind", "moon", t("wd.h"), t("sd.wind"), C.wind, windBody(r)),
    notes: secP("r-notes", "sticky-note", t("nt.h"), t("nt.d"), ruleSecs.nt.chip(), ruleSecs.nt.body()),
    kind: secP("r-kind", "notebook-pen", t("kn.h"), t("sd.kind"), C.kind, kindBody(r)),
    home: secP("r-home", "house", t("hm.h"), t("sd.home"), C.home, homeBody(r)),
    sch: secP("r-sch", "book-open", t("sch.h"), t("sd.sch"), C.sch, `    ${tt.html(r)}${r.schedules.map((x, i) => x.tt ? "" : `<div class="sch" data-s="${i}">
      <div class="row"><input id="f-sn${i}" class="sp" data-f="name" placeholder="${esc(t("sch.namePh"))}" aria-label="${esc(t("sch.name"))}" value="${esc(x.name)}"><label class="row"><input type="checkbox" data-f="on" ${x.on ? "checked" : ""}> ${t("on")}</label></div>
      ${chipRow(t("wd").map((n, d) => chipBtn(`data-day="${d + 1}"`, n, (x.days || []).includes(d + 1))), { style: "margin:8px 0" })}
      <div class="row"><span class="row tm">${t("from")} <input type="time" id="f-ss${i}" data-f="start" aria-label="${esc(t("start"))}" value="${esc(x.start)}"> ${t("to")} <input type="time" id="f-se${i}" data-f="end" aria-label="${esc(t("end"))}" value="${esc(x.end)}"></span><span class="sp"></span><button class="bad" data-del="${i}">${ic("trash-2")} ${t("delete")}</button></div><div data-sw>${timeWarn(x, x.on, true)}</div></div>`).join("") || (st && st.timetable ? "" : `<p class="mute">${ic("inbox")} ${t("sch.none")}</p>`)}
    <button id="addSch">${ic("plus")} ${t("sch.add")}</button>`),
    zone: secP("r-zone", "map-pin", t("zone.h"), t("sd.zone"), C.zone, `    ${r.zones.map((z, i) => `<div class="sch zrow" data-z="${i}"><span class="ib">${ic("map-pin")}</span><span class="x"><b>${esc(z.name || t("zone.newName"))}</b><span class="mute">${t("zone.r")} ${+z.r || 150} m${(z.wifi || []).length ? " · " + ic("wifi") + " " + z.wifi.length : ""}${zoneOk(z) ? "" : " · " + t("zone.badCoord")}</span></span><button data-zedit="${i}">${ic("map")} ${t("zone.editB")}</button><button class="bad" data-zdel="${i}" aria-label="${esc(t("delete"))}">${ic("trash-2")}</button></div>`).join("") || `<p class="mute">${ic("inbox")} ${t("zone.none")}</p>`}
    <button id="addZone" ${r.zones.length >= 10 ? "disabled" : ""}>${ic("plus")} ${t("zone.add")}</button>
    <p class="mute">${ic("lightbulb")} ${t("zone.tip")}</p>`),
    trk: secP("r-trk", "route", t("trk.h"), t("sd.trk"), C.trk, `    <select id="f-tm" aria-label="${esc(t("trk.h"))}">${[0, 1, 5, 10, 15, 30, 60].map(v => `<option value="${v}" ${r.trackMin === v ? "selected" : ""}>${v ? fmt(v * 60000) : t("off")}</option>`).join("")}${[0, 1, 5, 10, 15, 30, 60].includes(r.trackMin) ? "" : `<option selected value="${r.trackMin}">${fmt(r.trackMin * 60000)}</option>`}</select>
    <p class="mute">${ic("map")} ${t("trk.tip")}</p>
    <label for="f-spd" style="display:block;margin-top:12px">${ic("gauge")} ${t("spd.h")}</label>
    <select id="f-spd" style="width:100%;margin:6px 0 0">${[0, 40, 60, 80].map(v => `<option value="${v}" ${(r.speedAlert | 0) === v ? "selected" : ""}>${v ? t("spd.kmh", v) : t("off")}</option>`).join("")}${[0, 40, 60, 80].includes(r.speedAlert | 0) ? "" : `<option selected value="${r.speedAlert | 0}">${t("spd.kmh", r.speedAlert | 0)}</option>`}</select>
    <p class="mute">${ic("lightbulb")} ${t("spd.tip")}${r.trackMin ? "" : " " + t("spd.needTrk")}</p>`),
    more: secP("r-more", "construction", t("more.h"), t("sd.more"), C.more, `    ${gateNote("block")}<label for="f-bn" style="display:block">${ic("package")} ${t("ni.h")}</label><select id="f-bn" style="width:100%;margin:6px 0 0">${[["off", "ni.off", 0], ["ask", "ni.ask", !feat("block").ok], ["none", "ni.none", isBasic()]].map(([v, k, dis]) => `<option value="${v}" ${(r.noInstall ? "none" : r.blockNew ? "ask" : "off") === v ? "selected" : ""} ${dis && !(v === "none" ? r.noInstall : v === "ask" && r.blockNew && !r.noInstall) ? "disabled" : ""}>${t(k)}</option>`).join("")}</select>
    ${canFeat("lockLocation") ? "" : gateNote("lockLocation")}<div class="${canFeat("lockLocation") ? "" : "gated"}"><label class="row" style="margin-top:8px"><input type="checkbox" id="f-ll" ${r.lockLocation ? "checked" : ""}><span class="sp">${ic("map-pin")} ${t("more.loc")}</span></label></div>
    <div class="${isBasic() ? "gated" : ""}"><label class="row" style="margin-top:8px"><input type="checkbox" id="f-na" ${r.noAirplane ? "checked" : ""}><span class="sp">${ic("plane")} ${t("more.air")}</span></label></div>${moreOwnerNote(r)}
    <div class="${isBasic() ? "gated" : ""}" style="margin-top:12px"><label for="f-frp" style="display:block">${ic("shield")} ${t("frp.h")}</label>
    <input type="text" id="f-frp" inputmode="numeric" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="${esc(t("frp.ph"))}" value="${esc((r.frpIds || []).join(" "))}" style="width:100%;margin-top:6px">
    <p class="mute" id="frpS">${frpStatus(r)}</p>
    <details><summary>${t("frp.how")}</summary><p class="mute">${t("frp.tip")}</p></details></div>${isBasic() ? needOwner(t("no.frp")) : ""}`),
    dns: secP("r-dns", "shield", t("dns.h"), t("sd.dns"), C.dns, `    <select id="f-dns" aria-label="${esc(t("dns.h"))}">${DNS().map(([v, n, ss]) => `<option value="${v}" ${r.safeDns === v ? "selected" : ""}>${n}${ss ? " · " + t("dns.ss") : ""}</option>`).join("")}<option value="__c" ${r.safeDns && !DNS().some(d => d[0] === r.safeDns) ? "selected" : ""}>${t("dns.custom")}</option></select>
    <input type="text" id="f-dnsc" placeholder="dns.example.com" autocapitalize="off" autocorrect="off" spellcheck="false" value="${esc(DNS().some(d => d[0] === r.safeDns) ? "" : r.safeDns)}" style="margin-top:8px;${r.safeDns && !DNS().some(d => d[0] === r.safeDns) ? "" : "display:none"}" aria-label="${esc(t("dns.custom"))}">
    <div id="dnsP"></div>
    <p class="mute">${ic("eye-off")} ${t("dns.tip")}</p>
    ${isBasic() && canFeat("dns") ? `<p class="mute">${ic("info")} ${t("dns.basicWss")}</p>` : ""}
    <div class="${isBasic() ? "gated" : ""}"><label class="row" style="margin-top:8px"><input type="checkbox" id="f-nv" ${r.noVpn ? "checked" : ""}><span class="sp">${ic("shield")} ${t("dns.novpn")}</span></label>
    <p class="mute">${ic("info")} ${t("dns.novpn.tip")}</p></div>${isBasic() ? needOwner(t("no.vpn")) : ""}`),
    web: secP("r-web", "globe", t("web.h"), t("sd.web"), C.web, `    <div class="${isBasic() ? "gated" : ""}"><label class="row"><input type="checkbox" id="f-ni" ${r.noIncognito ? "checked" : ""}><span class="sp">${ic("eye-off")} ${t("web.inc")}</span></label>
    <label for="f-wm" style="display:block;margin-top:12px">${t("web.mode")}</label>
    <select id="f-wm" style="margin-top:6px"><option value="block" ${webOnly(r) ? "" : "selected"}>${t("web.m.block")}</option><option value="only" ${webOnly(r) ? "selected" : ""}>${t("web.m.only")}</option></select>
    <div id="webB" style="${webOnly(r) ? "display:none" : ""}"><label for="f-wb" style="display:block;margin-top:12px">${ic("ban")} ${t("web.block")}</label>
    <textarea id="f-wb" rows="4" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="tiktok.com&#10;roblox.com" style="width:100%;margin-top:6px">${esc((r.webBlock || []).filter(h => h !== "*").join("\n"))}</textarea></div>
    <label for="f-wa" style="display:block;margin-top:12px">${ic("circle-check")} ${t("web.allow")}</label>
    <textarea id="f-wa" rows="3" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="wikipedia.org" style="width:100%;margin-top:6px">${esc((r.webAllow || []).join("\n"))}</textarea>
    <p class="mute">${ic("info")} ${t("web.tip")}</p>
    <p class="mute">${ic("send")} ${t("web.ask")}</p>
    <div id="webLeak">${webLeakHtml(r)}</div></div>${isBasic() ? needOwner(t("no.web")) : ""}`),
    calls: secP("r-calls", "phone", t("calls.h"), t("sd.calls"), C.calls, callsBody(r)),
    anti: secP("r-anti", "lock-keyhole", t("anti.h"), t("sd.anti"), C.anti, `    <label class="row"><input type="checkbox" id="f-ps" ${r.pinShot !== false ? "checked" : ""}><span class="sp">${ic("camera")} ${t("anti.shot")}</span></label>
    <p class="mute">${ic("info")} ${t("anti.shotTip")}</p>
    <label class="row" style="margin-top:8px"><input type="checkbox" id="f-ha" ${r.hideApp ? "checked" : ""}><span class="sp">${ic("eye-off")} ${t("anti.hideApp")}</span></label>
    <p class="mute">${ic("info")} ${t("anti.hideAppTip")}</p>
    <div class="${isBasic() ? "gated" : ""}" style="margin-top:8px"><label class="row"><input type="checkbox" id="f-nd" ${r.noDebug ? "checked" : ""}><span class="sp">${ic("code")} ${t("anti.debug")}</span></label></div>
    ${isBasic() ? needOwner(t("no.anti")) + `<p class="mute">${ic("shield")} ${t("anti.basic")}</p>`
      : `<p class="mute">${ic("lock")} ${t("anti.owner")}</p>`}`),
    // own row (owner 2026-11-17: it sat at the bottom of "Chống lách", easy to miss when a bank app refuses)
    bank: Array.isArray(r.accPause) ? secP("r-bank", "landmark", t("bank.t"), t("sd.bank"), bankChip(r), bankBox(r)) : "",
  };
}
// website rules (Chrome/Edge managed config): "only" = webBlock ["*"] + webAllow. Other browsers ignore them: offer to block those apps.
const webOnly = r => (r.webBlock || []).includes("*");
const webLeaks = r => (r.safeDns || r.noIncognito || (r.webBlock || []).length) ? (st.webOther || []).filter(p => !r.blocked.includes(p)) : [];
const webHosts = v => [...new Set(v.split(/[\s,]+/).map(x => x.trim().toLowerCase().replace(/^[a-z]+:\/\//, "").replace(/[\/?#:].*$/, "").replace(/^(\*\.|www\.)/, "")).filter(x => /^[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(x)))].slice(0, 300);
function webLeakHtml(r) {
  const l = webLeaks(r); if (!l.length) return "";
  const names = l.map(p => ((st.apps || []).find(a => a.pkg === p) || {}).label || p);
  return `<div class="alert warn" style="display:block">${ic("triangle-alert")} ${t("web.leak", esc(names.join(", ")))}<div style="margin-top:8px"><button id="webLeakB">${ic("ban")} ${t("web.leakB")}</button></div></div>`;
}
function monWould() {   // monitor only: what strict mode would block right now (state.wouldBlock: pkg -> reason)
  const w = st.wouldBlock || {}, names = Object.keys(w).map(p => ((st.apps || []).find(a => a.pkg === p) || {}).label || p);
  return names.length ? t("mon.would", esc(names.slice(0, 8).join(", ")) + (names.length > 8 ? " …" : "")) : t("mon.none");
}
function rulesTab(b) {
  const r = edit, S = ruleRows(ruleSecs(r)), segs = [["time", "timer", t("rules.segTime")], ["safe", "shield", t("rules.segSafe")]];
  b.innerHTML = `<div class="rtop"><span class="sp"></span><button type="button" class="pill" id="tplOpen" aria-haspopup="dialog">${ic("layers")} ${t("tpl.apply")}</button></div>
    ${modeAlive.planned(r.mode) ? `<div class="alert warn" id="modeBar" style="font-weight:400;margin-bottom:10px">${ic("calendar")} <b>${esc(t("md.plan", r.mode.name, dm(dkey(r.mode.from)), dm(dkey(r.mode.until - 36e5))))}</b><p class="mute" style="margin:4px 0 8px">${t("md.pback")}</p><button type="button" class="bad" id="modeEnd">${ic("x")} ${t("cancel")}</button></div>` : modeAlive(r.mode) ? `<div class="alert warn" id="modeBar" style="font-weight:400;margin-bottom:10px">${ic("timer")} <b>${esc(t("md.on", r.mode.name, modeEnd(r.mode.until)))}</b><p class="mute" style="margin:4px 0 8px">${t("md.back")}</p><button type="button" class="bad" id="modeEnd">${ic("x")} ${t("md.end")}</button></div>` : ""}
    <div class="card" id="monCard"><label class="row"><input type="checkbox" id="f-mon" ${r.monitor ? "checked" : ""}><span class="sp">${ic("eye")} <b>${t("mon.h")}</b></span></label>
    <p class="mute">${t("mon.p")}</p>${r.monitor ? `<p class="mute" id="monWould">${monWould()}</p>` : ""}</div>
    <div id="rsx">${segs.map(([id, i, n]) => secGrp(n, RSEG[id].map(k => S[k]))).join("")}</div>`;
  $("#tplOpen").onclick = tplSheet;
  if ($("#modeEnd")) $("#modeEnd").onclick = modeEndNow;
  $("#f-mon").onchange = e => { if (!edit) return; edit.monitor = e.target.checked; changed(); rulesTab(b); };
  rulesWire($("#rsx"), r);
}
// "Áp mẫu…": the templates card as a sheet
function tplSheet() {
  const body = () => { const T = allTpl(); if (tplSel >= T.length) tplSel = 0;
    const tcur = T[tplSel], nUser = T.length - PRESET_D.length, multi = reachKids().length > 1;
    return { tcur, html: `<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("layers", t("tpl.h"))}    <p class="mute" style="margin:0 0 8px">${t("tpl.p")}</p>
    ${chipRow(T.map((x, i) => chipBtn(`data-tpl="${i}"`, esc(x.name), i === tplSel)), { aria: t("tpl.h") })}
    <div class="mute" style="margin-top:8px">${esc(tcur.name)}: ${tplSummary(tcur)}</div>
    <div class="row" style="margin-top:10px"><button class="pri sp" id="tplGo">${ic("check")} ${t("tpl.applyTo", esc(cur.name))}</button><button class="sp" id="tplTemp">${ic("timer")} ${t("md.btn")}</button></div>
    <div class="row" style="margin-top:8px">${multi ? `<button class="sp" id="tplMulti">${ic("clipboard-copy")} ${t("tpl.applyMany")}</button>` : ""}</div>
    <div class="row" style="margin-top:8px"><button class="sp" id="tplSave">${ic("save")} ${t("tpl.saveCur")}</button>${tplSel >= PRESET_D.length ? `<button class="bad" id="tplDel">${ic("trash-2")} ${t("tpl.del")}</button>` : ""}</div>
    ${nUser ? "" : `<p class="mute">${t("tpl.noOwn")}</p>`}</div>` }; };
  const wire = (pop, done) => {
    const { tcur } = body();
    pop.querySelector("#askNo").onclick = () => done(false);
    pop.querySelectorAll("[data-tpl]").forEach(x => x.onclick = () => { tplSel = +x.dataset.tpl; pop.innerHTML = body().html; wire(pop, done); const f = pop.querySelector(`[data-tpl="${tplSel}"]`); if (f) f.focus(); });
    pop.querySelector("#tplGo").onclick = () => tplApply(tcur);
    pop.querySelector("#tplTemp").onclick = () => modeApply(tcur);
    if (pop.querySelector("#tplMulti")) pop.querySelector("#tplMulti").onclick = () => tplMulti(tcur);
    pop.querySelector("#tplSave").onclick = tplSave;
    if (pop.querySelector("#tplDel")) pop.querySelector("#tplDel").onclick = async () => {
      if (!(await ask(t("tpl.askDel", tcur.name), t("delete"), true))) return;
      saveTpl(userTpl().filter(t => t.name !== tcur.name)); tplSel = 0; if (cur) render();
    };
  };
  sheet(body().html, wire);
}
// Sticky notes (docs/protocol.md "Sticky notes", kid 0.9.96): state.sticky = the phone's whole list; the `note` command = set / del / clear.
// Not part of the rules JSON. Kept on ruleSecs (no new page global): body/chip = the "Ghi chú nổi" part of the kid-home row, wire = its buttons,
// sheet = the editor (text, colour, photo / video through the Files upload, https link), send = one `note set`.
ruleSecs.nt = {
  col: { yellow: "#fff3a3", pink: "#ffd0e0", blue: "#cfe6ff", green: "#d3f2c9", purple: "#e3d4ff" },
  list() { return (Array.isArray(st && st.sticky) ? st.sticky : []).filter(x => x && x.id && (x.by === "p" || x.by === "k")); },
  chip() { const n = this.list().length; return n ? [t("nt.chip", n), "ok"] : [t("off")]; },
  body() {
    const L = this.list(), mi = { img: "image", video: "video", web: "globe" }, ib = (a, id, icn, k) => `<button type="button" class="ib2" data-nt="${a}" data-id="${id}" aria-label="${esc(t(k))}" title="${esc(t(k))}">${ic(icn)}</button>`;
    const rows = L.map(n => {
      const who = n.by === "p" ? n.who || t("nt.byP") : t("nt.byK"), pv = String(n.text || "").replace(/\s+/g, " ").slice(0, 90), on = n.on !== false;
      return `<div class="row" style="align-items:flex-start;flex-wrap:nowrap;margin-top:10px"><span aria-hidden="true" style="flex:none;width:16px;height:16px;margin-top:3px;border-radius:5px;border:1px solid rgba(0,0,0,.25);background:${this.col[n.color] || this.col.yellow}"></span>
        <span class="sp" style="min-width:0"><b>${esc(who)}</b>${on ? "" : ` <span class="mute">· ${t("nt.hidden")}</span>`}<br><span class="mute" style="overflow-wrap:anywhere">${n.media && mi[n.media.kind] ? ic(mi[n.media.kind]) + " " : ""}${esc(pv)}</span></span>
        ${ib("edit", n.id, "pencil", "nt.edit")}${ib("tog", n.id, on ? "eye-off" : "eye", on ? "nt.hide" : "nt.show")}${ib("del", n.id, "trash-2", "nt.del")}</div>`;
    }).join("");
    return `    ${rows || `<p class="mute">${t("nt.empty")}</p>`}
    <div class="row" style="margin-top:12px"><button type="button" class="pri" id="nt-add" data-nt="add">${ic("plus")} ${t("nt.add")}</button>${L.some(n => n.by === "p") ? `<button type="button" id="nt-clr" class="bad" data-nt="clr">${ic("trash-2")} ${t("nt.clr")}</button>` : ""}</div>`;
  },
  wire(b) {
    if (b._kgNt) return; b._kgNt = 1;   // b outlives renders: one delegated listener
    b.addEventListener("click", async e => {
      const x = e.target.closest("[data-nt]"); if (!x || !b.contains(x)) return;
      const a = x.dataset.nt, n = this.list().find(q => q.id === x.dataset.id);
      if (a === "add") this.sheet();
      else if (a === "edit" && n) this.sheet(n);
      else if (a === "tog" && n) this.send({ id: n.id, text: n.text, color: n.color, on: n.on === false, ...(n.media ? { media: n.media } : {}) });
      else if (a === "del" && n) { if (await ask(t("nt.askDel"), t("nt.del"), true)) this.run({ op: "del", nid: n.id }, "nt.gone"); }
      else if (a === "clr") { if (await ask(t("nt.askClr"), t("nt.clr"), true)) this.run({ op: "clear" }, "nt.gone"); }
    });
  },
  run(c, msg) { return cmd({ type: "note", ...c }, t(msg), false).then(r => { if (r) [800, 4000].forEach(ms => setTimeout(refresh, ms)); return r; }); },
  send(note, msg) { return this.run({ op: "set", note }, msg || "nt.sent"); },
  sheet(n) {
    const me = this, keep = n && n.media || null;
    let color = n && this.col[n.color] ? n.color : "yellow", kind = keep ? keep.kind : "", file = null;
    const hi = "border:3px solid currentColor", lo = "border:2px solid rgba(0,0,0,.25)";
    return sheet(`<div class="dp" role="dialog" aria-modal="true" aria-labelledby="askT">${sheetHead("sticky-note", t(n ? "nt.sheetEdit" : "nt.sheetNew"))}
      <textarea id="ntTx" rows="5" maxlength="500" placeholder="${esc(t("nt.ph"))}" aria-label="${esc(t("nt.h"))}" style="width:100%"></textarea>
      <p class="mute">${ic("lightbulb")} ${t("nt.hint")}</p>
      <div class="mute" style="margin-top:10px">${t("nt.color")}</div><div class="row" id="ntCol" role="radiogroup" aria-label="${esc(t("nt.color"))}"></div>
      <div class="mute" style="margin-top:10px">${t("nt.media")}</div><div class="row" id="ntMk"></div><div id="ntMb" style="margin-top:8px"></div>
      <div class="row" style="margin-top:14px"><button type="button" class="sp pri" id="ntOk">${ic("check")} ${t("nt.save")}</button></div></div>`, (pop, done) => {
      const $$ = s => pop.querySelector(s), ta = $$("#ntTx"); ta.value = n ? n.text || "" : "";
      const draw = () => {
        $$("#ntCol").innerHTML = Object.keys(me.col).map(c => `<button type="button" role="radio" aria-checked="${c === color}" data-c="${c}" aria-label="${esc(t("nt.c." + c))}" style="flex:none;width:36px;height:36px;padding:0;border-radius:50%;background:${me.col[c]};${c === color ? hi : lo}"></button>`).join("");
        $$("#ntMk").innerHTML = [["", "nt.none", "x"], ["img", "nt.img", "image"], ["video", "nt.vid", "video"], ["web", "nt.web", "globe"]]
          .filter(m => !(FXNO && (m[0] === "img" || m[0] === "video"))).map(m => `<button type="button" data-k="${m[0]}" class="${m[0] === kind ? "pri" : ""}" aria-pressed="${m[0] === kind}">${ic(m[2])} ${t(m[1])}</button>`).join("");
        $$("#ntMb").innerHTML = kind === "web" ? `<input id="ntUrl" type="url" inputmode="url" autocapitalize="off" spellcheck="false" placeholder="${esc(t("nt.urlPh"))}" aria-label="${esc(t("nt.web"))}" value="${esc(keep && keep.kind === "web" ? keep.url || "" : "")}" style="width:100%">`
          : kind ? `<input type="file" id="ntF" accept="${kind === "img" ? "image/*" : "video/*"}" hidden><button type="button" id="ntPick">${ic("upload")} ${t("nt.pick")}</button> <span class="mute">${file ? esc(file.name) : keep && keep.kind === kind ? ic("check") : ""}</span>` : "";
        const f = $$("#ntF"); if (f) { $$("#ntPick").onclick = () => f.click(); f.onchange = () => { file = f.files[0] || null; draw(); }; }
      };
      pop.addEventListener("click", e => {
        const c = e.target.closest("[data-c]"), k = e.target.closest("[data-k]");
        if (c) { color = c.dataset.c; draw(); } else if (k && k.dataset.k !== kind) { kind = k.dataset.k; file = null; draw(); }
      });
      $$("#ntOk").onclick = async () => {
        const tx = ta.value.trim().slice(0, 500), ok = $$("#ntOk"); let media;   // undefined = no media key, null = remove it
        if (kind === "web") { const u = ($$("#ntUrl").value || "").trim(); if (!/^https:\/\/[^\s/]+\S*$/i.test(u)) return toast("warn|" + t("nt.badUrl")); media = { kind, url: u }; }
        else if (kind && file) {
          ok.disabled = true; ok.textContent = t("nt.upl");
          fxSend([file]); const job = fx.jobs[0];
          while (/^(queue|run)$/.test(job.state)) await new Promise(r => setTimeout(r, 300));
          if (job.state === "err" || job.state === "stop" || !job.fid) { ok.disabled = false; ok.innerHTML = `${ic("check")} ${t("nt.save")}`; return toast("err|" + (job.err || t("nt.upErr"))); }
          media = { kind, fid: job.fid };
        } else if (kind && keep && keep.kind === kind) media = keep;
        else if (kind) return toast("warn|" + t("nt.empty2"));
        else if (keep) media = null;
        if (!tx && !media) return toast("warn|" + t("nt.empty2"));
        done(true);
        me.send({ ...(n ? { id: n.id } : {}), text: tx, color, on: n ? n.on !== false : true, ...(media !== undefined ? { media } : {}) });
      };
      draw(); ta.focus();
    });
  },
};
function rulesWire(b, r) {
  // only some sections are on screen: a missing control gets a throwaway element instead of a null
  const $ = s => b.querySelector(s) || document.createElement("i");
  // chips follow edits that don't redraw the tab (selects, checkboxes, typing)
  ruleSecs.nt.wire(b);
  const chips = () => setTimeout(() => { if (!b.isConnected || !edit) return; const c = ruleChips(edit); Object.keys(c).forEach(k => setChip(b, "r-" + k, c[k])); });
  if (!b._kgChips) { b._kgChips = 1; b.addEventListener("change", chips); b.addEventListener("input", chips); }   // b outlives renders: once only
  b.querySelectorAll("[data-g]").forEach(box => {
    const i = +box.dataset.g, g = r.groups[i];
    $("#f-gn" + i).oninput = e => { g.name = e.target.value.slice(0, 40); changed(); };
    $("#f-gm" + i).onchange = e => { g.min = clampN(e.target.value, 0, 1440, 0); e.target.value = g.min; changed(); };
    $("#g-hon" + i).onchange = e => { g.hours = e.target.checked ? [{ days: [1, 2, 3, 4, 5, 6, 7], start: "19:00", end: "20:00" }] : []; changed(); document.activeElement.blur(); render(); };
    const h = (g.hours || [])[0];
    if (h) {
      box.querySelectorAll("[data-gday]").forEach(d => d.onclick = () => { const n = +d.dataset.gday; h.days = h.days.includes(n) ? h.days.filter(v => v !== n) : h.days.concat(n).sort(); if (!h.days.length) { toast("warn|" + t("grp.oneDay")); h.days = [n]; } changed(); document.activeElement.blur(); render(); });
      $("#f-gs" + i).onchange = e => { h.start = e.target.value || h.start; changed(); };
      $("#f-ge" + i).onchange = e => { h.end = e.target.value || h.end; changed(); };
    }
    const det = box.querySelector("[data-gopen]");
    det.ontoggle = () => { det.open ? gOpen.add(g.id) : gOpen.delete(g.id); };
    box.querySelectorAll("[data-gp]").forEach(c => c.onchange = () => {
      const p = c.dataset.gp, s = new Set(g.pkgs || []);
      c.checked ? s.add(p) : s.delete(p);
      if (s.size > 100) { c.checked = false; return toast("warn|" + t("grp.max100")); }
      g.pkgs = [...s]; changed();
      box.querySelector("summary").textContent = grpSum(s.size);
    });
    box.querySelector("[data-gdel]").onclick = async () => { if (!(await ask(t("grp.askDel", g.name), t("delete"), true))) return; r.groups.splice(i, 1); changed(); render(); };
  });
  $("#addGroup").onclick = () => {
    if (r.groups.length >= 10) return;
    const g = { id: newId("g"), name: t("grp.newName"), pkgs: [], min: 60, hours: [] };
    r.groups.push(g); gOpen.add(g.id); changed(); document.activeElement.blur(); render();
    const n = $("#f-gn" + (r.groups.length - 1)); if (n) { n.focus(); n.select(); }
  };
  $("#f-um").onchange = e => { r.unlockMin = +e.target.value; changed(); };
  if ($("#totpNew")) $("#totpNew").onclick = totpSetup;
  if ($("#totpDone")) $("#totpDone").onclick = () => { totpShown = null; render(); };
  if ($("#totpCode")) { const i = $("#totpCode"); i.oninput = () => { totpShown.code = i.value; };
    i.onkeydown = e => { if (e.key === "Enter") totpCheck(); }; $("#totpCheck").onclick = totpCheck; $("#totpCancel").onclick = () => { totpShown = null; render(); }; }
  if ($("#totpOff")) $("#totpOff").onclick = async () => { if (await cmd({ type: "totpSet", secret: "" }, t("totp.offDone"), [t("totp.askOff"), t("turnOff"), true])) { totpShown = null; render(); } };
  b.querySelectorAll("[data-c]").forEach(box => {
    const c = r.chores[+box.dataset.c], i = +box.dataset.c;
    $("#f-cn" + i).oninput = e => { c.name = e.target.value.slice(0, 40); changed(); };
    $("#f-cm" + i).onchange = e => { c.min = clampN(e.target.value, 5, 120, 20); e.target.value = c.min; changed(); };
    box.querySelector("[data-cdel]").onclick = async () => { if (!(await ask(t("chore.askDel", c.name), t("delete"), true))) return; r.chores.splice(i, 1); changed(); render(); };
  });
  $("#addChore").onclick = () => {
    if (r.chores.length >= 20) return;
    r.chores.push({ id: newId("c"), name: t("chore.newName"), min: 20 }); changed(); render();
    const n = $("#f-cn" + (r.chores.length - 1)); if (n) { n.focus(); n.select(); }
  };
  b.querySelectorAll("[data-z]").forEach(box => {
    const i = +box.dataset.z, z = r.zones[i];
    box.querySelector("[data-zedit]").onclick = async () => { const v = await pickPlace(z); if (!v) return; Object.assign(z, v); changed(); render(); };
    box.querySelector("[data-zdel]").onclick = async () => { if (!(await ask(t("zone.askDel", z.name), t("delete"), true))) return; r.zones.splice(i, 1); changed(); render(); };
  });
  $("#addZone").onclick = async () => {
    if (r.zones.length >= 10) return;
    const v = await pickPlace({ name: "", r: 150 }); if (!v) return;
    r.zones.push({ id: newId("z"), ...v }); changed(); render();
  };
  // switch: off keeps the limit in dailySaved (min = 0, byDay = [] meanwhile), on puts it back (owner 2026-11-19)
  if ($("#f-don")) $("#f-don").onchange = e => {
    if (e.target.checked && r.dailySaved) { r.dailyMin = r.dailySaved.min; r.dailyByDay = r.dailySaved.byDay.slice(); r.dailySaved = null; }
    else if (!e.target.checked && !r.dailySaved) { r.dailySaved = { min: r.dailyMin || 0, byDay: r.dailyByDay.slice() }; r.dailyMin = 0; r.dailyByDay = []; }
    changed(); render();
  };
  if ($("#f-dmode")) $("#f-dmode").onchange = e => { r.dailyByDay = e.target.value === "by" ? Array(7).fill(r.dailyMin || 0) : []; changed(); document.activeElement.blur(); render(); };
  if ($("#f-daily")) $("#f-daily").onchange = e => { r.dailyMin = +e.target.value; changed(); };
  b.querySelectorAll("[data-d]").forEach(x => x.oninput = () => { const v = Math.min(1440, Math.max(0, Math.round(+x.value || 0))); r.dailyByDay[+x.dataset.d] = v; if (x.value !== "" && +x.value !== v) x.value = v; changed(); });
  b.querySelectorAll("[data-s]").forEach(box => {
    const x = r.schedules[+box.dataset.s];
    const sw = () => { box.querySelector("[data-sw]").innerHTML = timeWarn(x, x.on, true); };
    box.querySelectorAll("[data-f]").forEach(f => f.onchange = f.oninput = () => { x[f.dataset.f] = f.type === "checkbox" ? f.checked : f.value; sw(); changed(); });
    box.querySelectorAll("[data-day]").forEach(d => d.onclick = () => { const n = +d.dataset.day; x.days = (x.days || []).includes(n) ? x.days.filter(v => v !== n) : (x.days || []).concat(n).sort(); changed(); render(); });
    box.querySelector("[data-del]").onclick = async () => { if (!(await ask(t("sch.askDel"), t("delete"), true))) return; r.schedules.splice(+box.dataset.s, 1); changed(); render(); };
  });
  tt.wire(r);
  $("#addSch").onclick = () => { r.schedules.push({ name: t("sch.class"), on: true, days: [1, 2, 3, 4, 5], start: "07:00", end: "11:30" }); changed(); render(); };
  $("#f-tm").onchange = e => { r.trackMin = +e.target.value; changed(); };
  if ($("#f-spd")) $("#f-spd").onchange = e => { r.speedAlert = +e.target.value; changed(); };
  $("#f-bn").onchange = e => { const v = e.target.value; r.blockNew = v !== "off"; r.noInstall = v === "none"; changed(); };
  $("#f-ll").onchange = e => { r.lockLocation = e.target.checked; changed(); };
  $("#f-na").onchange = e => { r.noAirplane = e.target.checked; changed(); };
  $("#f-dns").onchange = e => {
    const c = $("#f-dnsc");
    if (e.target.value === "__c") { c.style.display = ""; c.focus(); return; }   // wait for a host to be typed
    c.style.display = "none"; r.safeDns = e.target.value; changed();
  };
  $("#f-dnsc").onchange = e => { r.safeDns = e.target.value.trim().toLowerCase(); changed(); dnsP(); };
  // timed pause of safe DNS: rules.safeDnsPauseUntil (ms). The phone ends it by itself at that time.
  const dnsP = () => {
    const el = $("#dnsP"); if (!el) return;
    const left = (+r.safeDnsPauseUntil || 0) - Date.now();
    if (!r.safeDns) { el.innerHTML = ""; return; }
    el.innerHTML = left > 0
      ? `<div class="row" style="margin-top:8px"><span class="sp">${ic("pause")} ${t("dns.pausedLeft", Math.ceil(left / 60000))}</span><button id="dnsResume">${ic("play")} ${t("dns.resume")}</button></div>`
      : `<button id="dnsPause" style="margin-top:8px">${ic("pause")} ${t("dns.pause")}</button>`;
    const b1 = $("#dnsPause"), b2 = $("#dnsResume");
    if (b1) b1.onclick = () => { r.safeDnsPauseUntil = Date.now() + 30 * 60000; changed(); dnsP(); };
    if (b2) b2.onclick = () => { r.safeDnsPauseUntil = 0; changed(); dnsP(); };
  };
  $("#f-dns").addEventListener("change", () => dnsP());
  dnsP();
  $("#f-frp").onchange = e => { const ids = [...new Set(e.target.value.split(/[^0-9]+/).filter(x => x.length >= 10 && x.length <= 30))].slice(0, 5); r.frpIds = ids; e.target.value = ids.join(" "); changed(); };
  $("#f-nv").onchange = e => { r.noVpn = e.target.checked; changed(); };
  const wl = () => { const el = $("#webLeak"); if (el) el.innerHTML = webLeakHtml(r); const b = $("#webLeakB"); if (b) b.onclick = () => { r.blocked = [...new Set([...r.blocked, ...webLeaks(r)])]; changed(); wl(); }; };
  if ($("#f-ni")) {
    $("#f-ni").onchange = e => { r.noIncognito = e.target.checked; changed(); wl(); };
    $("#f-wm").onchange = e => { const only = e.target.value === "only"; r.webBlock = only ? ["*"] : webHosts($("#f-wb").value); $("#webB").style.display = only ? "none" : ""; changed(); wl(); };
    $("#f-wb").onchange = e => { const h = webHosts(e.target.value); r.webBlock = webOnly(r) ? ["*"] : h; e.target.value = h.join("\n"); changed(); wl(); };
    $("#f-wa").onchange = e => { const h = webHosts(e.target.value); r.webAllow = h; e.target.value = h.join("\n"); changed(); };
    wl();
  }
  const bw = () => { $("#bedW").innerHTML = r.bedByDay.length ? "" : timeWarn(r.bedtime, r.bedtime.on); };
  $("#f-bed").onchange = e => { r.bedtime.on = e.target.checked; bw(); changed(); };
  $("#f-bs").onchange = e => { r.bedtime.start = e.target.value; bw(); changed(); };
  $("#f-be").onchange = e => { r.bedtime.end = e.target.value; bw(); changed(); };
  $("#f-bmode").onchange = e => { const w = r.bedtime.start + "-" + r.bedtime.end; r.bedByDay = e.target.value === "by" ? Array(7).fill(/^\d\d:\d\d-\d\d:\d\d$/.test(w) ? w : "21:30-06:30") : []; changed(); document.activeElement.blur(); render(); };
  const bedSet = (i, a, b) => { r.bedByDay[i] = a && b ? a + "-" + b : ""; changed(); };
  b.querySelectorAll("[data-bnon]").forEach(x => x.onchange = () => { const i = +x.dataset.bnon, w = r.bedtime.start + "-" + r.bedtime.end; r.bedByDay[i] = x.checked ? (/^\d\d:\d\d-\d\d:\d\d$/.test(w) ? w : "21:30-06:30") : ""; changed(); render(); });
  b.querySelectorAll("[data-bns]").forEach(x => x.onchange = () => { const i = +x.dataset.bns, y = b.querySelector(`[data-bne="${i}"]`); bedSet(i, x.value, y && y.value); });
  b.querySelectorAll("[data-bne]").forEach(x => x.onchange = () => { const i = +x.dataset.bne, y = b.querySelector(`[data-bns="${i}"]`); bedSet(i, y && y.value, x.value); });
  $("#f-om").onchange = e => { r.oneMore = e.target.checked; changed(); };
  if ($("#f-urg")) $("#f-urg").onchange = e => { r.urgentOpen = e.target.checked; changed(); };
  if ($("#f-unu")) $("#f-unu").onchange = e => { r.unusualAlert = e.target.checked; changed(); };
  $("#f-lost").onchange = e => { r.lostOn = e.target.checked; changed(); render(); };
  $("#f-lostL").onchange = e => { r.lostLock = e.target.checked; changed(); };
  $("#f-lostR").onchange = e => { r.lostRing = e.target.checked; changed(); };
  $("#f-lostm").oninput = e => { r.lostMsg = e.target.value.slice(0, 200); changed(); };
  $("#f-lostp").oninput = e => { r.lostPhone = e.target.value.replace(/[^\d+\-() ]/g, "").slice(0, 20); changed(); };
  callsWire(r, $);
  wireComfort(b, r);
  $("#f-hm").onchange = e => { r.launcher.on = e.target.checked; changed(); };
  $("#f-hms").onchange = e => { r.launcher.style = e.target.value; changed(); };
  $("#f-hmset").onchange = e => { r.launcher.settings = e.target.checked; changed(); };
  $("#f-hmn").onchange = e => { r.launcher.notes = e.target.checked; changed(); };
  $("#f-hmlock").onchange = e => { r.launcher.lockCustom = e.target.checked; changed(); };
  $("#f-hmshade").onchange = e => { r.launcher.shade = e.target.checked; changed(); };
  $("#f-ps").onchange = e => { r.pinShot = e.target.checked; changed(); };
  $("#f-ha").onchange = e => { r.hideApp = e.target.checked; changed(); };
  $("#f-nd").onchange = e => { r.noDebug = e.target.checked; changed(); };   // confirm: CONFIRM["f-nd"] (kid.js)
  bankBind(r);
}
// Apps that refuse to open while any accessibility service is on (banks, some wallets / games): the phone turns
// KidGuard's off while one is used (rules.accPause; owner mode, or basic mode set up over adb). Any app can be picked; a package name can be typed
// for one not installed yet. Picked apps first, then A-Z.
// Columns, one per thing an app may refuse (owner 2026-11-11: split, an app may check accessibility and not debugging).
// Older phones: no devPause = the accessibility box also pauses debugging; no vpnPause = no VPN column.
// tcpPause (2026-11-13): also close adb over the network (`adb usb`); split from devPause since the port only comes back on Wi-Fi.
function bankCols(r) {
  const dev = Array.isArray(r.devPause);
  return [{ k: "accPause", h: t(dev ? "bank.colAcc" : "bank.colAccDev") }]
    .concat(dev ? [{ k: "devPause", h: t("bank.colDev") }] : [], Array.isArray(r.tcpPause) ? [{ k: "tcpPause", h: t("bank.colTcp") }] : [],
      Array.isArray(r.vpnPause) ? [{ k: "vpnPause", h: "VPN" }] : []);
}
// "list updated <ago>" / why the daily fetch of the bank-app list failed (state.bankList {at, err}, newer phones)
// A failed daily fetch is only worth a red line once the list is 2 days old: the phone retries (Linh 2026-11-25: one
// UnknownHostException right after the 24 h mark looked like a fault). No-network errors in plain words.
const bankListHtml = () => { const b = st && st.bankList; if (!b) return ""; const err = b.err && !(b.at > 0 && Date.now() - b.at < 2 * 864e5)
  ? (/UnknownHost|Connect|Timeout|NoRouteToHost|SSL|Socket/.test(b.err) ? t("bank.listNet") : b.err) : ""; return err ? `<span class="err">${ic("triangle-alert")} ${t("bank.listErr", esc(err))}</span>${b.at > 0 ? " · " + t("bank.listAt", ago(b.at)) : ""}` : b.at > 0 ? `${ic("check")} ${t("bank.listAt", ago(b.at))}` : `${ic("hourglass")} ${t("bank.listNone")}`; };
// "N apps" / "N reporting an error" (state.refused: an app said it won't run, not on the list yet)
function bankChip(r) {
  const rf = (Array.isArray(st.refused) ? st.refused : []).length, n = new Set(bankCols(r).flatMap(c => r[c.k])).size;
  return rf ? [t("bank.chipRf", rf), "warn"] : n ? [t("bank.chip", n), "ok"] : [t("off")];
}
function bankBox(r) {
  const stuck = st.vpnStuck ? alertBox("warn", "triangle-alert", t("bank.vpnStuck"), "margin-top:8px") : "";
  // basic mode without WRITE_SECURE_SETTINGS: AccPause.able() is false, so the list silently does nothing (owner 2026-11-17, Nam: VNeID still asked)
  const noWss = st.caps && st.caps.owner === false && st.caps.wss === false ? alertBox("bad", "triangle-alert", t("bank.noWss"), "margin:0 0 8px") : "";
  const cols = bankCols(r), gt = `grid-template-columns:minmax(var(--bkn),1fr) repeat(${cols.length},var(--bkw));min-width:calc(var(--bkn) + ${cols.length} * (var(--bkw) + 4px) + 16px)`;
  const how = [t("bank.hAcc"), Array.isArray(r.devPause) ? t("bank.hDev") : "", Array.isArray(r.tcpPause) ? t("bank.tcpP") : "", Array.isArray(r.vpnPause) ? t("bank.vpnP") : "", t("bank.hBack")].filter(Boolean);
  // the table is the section (no inner fold: folded, it was one line), the column notes go under "What each column does"
  return `${noWss}<p class="mute" style="margin:0 0 8px">${t("bank.p")}</p>${stuck}
    <input id="bk-q" type="search" value="${esc(bankBox.q || "")}" placeholder="${esc(t("bank.find"))}" aria-label="${esc(t("bank.find"))}">
    <div class="bkt" role="table" aria-label="${esc(t("bank.t"))}" style="margin-top:6px"><div class="bkh" role="row" style="${gt}"><span role="columnheader" id="bk-n"></span>${cols.map(c => `<span role="columnheader">${esc(c.h)}</span>`).join("")}</div>
    <div id="bk-list" role="rowgroup"></div></div>
    <div class="row" style="margin-top:8px;flex-wrap:nowrap"><input id="bk-pkg" class="sp" placeholder="${esc(t("bank.pkg"))}" aria-label="${esc(t("bank.pkg"))}" autocapitalize="off" spellcheck="false" style="min-width:0">
    <button class="btn" id="bk-add" type="button">${t("bank.add")}</button></div><p class="mute" id="bk-err" hidden>${t("bank.bad")}</p>
    <div class="row" style="margin-top:8px"><button class="sp" id="bk-exp" type="button">${ic("clipboard-copy")} ${t("bank.exp")}</button><button class="sp" id="bk-imp" type="button">${ic("clipboard-paste")} ${t("bank.imp")}</button></div>
    ${typeof r.urgentOpen === "boolean" ? `<label class="row" style="margin-top:12px"><input type="checkbox" id="f-urg" ${r.urgentOpen ? "checked" : ""}><span class="sp">${ic("zap")} ${t("urg.on")}<br><span class="mute">${t("urg.hint")}</span></span></label>` : ""}
    ${typeof r.unusualAlert === "boolean" ? `<label class="row" style="margin-top:12px"><input type="checkbox" id="f-unu" ${r.unusualAlert ? "checked" : ""}><span class="sp">${ic("flame")} ${t("unu.on")}<br><span class="mute">${t("unu.hint")}</span></span></label>` : ""}
    <details style="margin-top:10px"><summary>${t("bank.how")}</summary><ul class="bkhow">${how.map(x => `<li>${x}</li>`).join("")}</ul></details>
    ${st.bankList ? `<p class="mute keep">${pendHtml("bklist", bankListHtml)}</p>` : ""}`;
}
bankBox.q = ""; bankBox.pk = new Set();   // search text + names showing their package: survive the redraw on every state
function bankBind(r) {
  const list = $("#bk-list"); if (!list) return;
  const cols = bankCols(r), gt = `grid-template-columns:minmax(var(--bkn),1fr) repeat(${cols.length},var(--bkw));min-width:calc(var(--bkn) + ${cols.length} * (var(--bkw) + 4px) + 16px)`;
  const fill = () => {
    const sets = cols.map(c => new Set(r[c.k])), apps = st.apps || [], inst = new Set(apps.map(a => a.pkg));
    const any = p => sets.some(x => x.has(p));
    const rf = new Set((Array.isArray(st.refused) ? st.refused : []).map(f => f.pkg));   // just said "won't open": on top, tagged
    const listed = [...new Set(cols.flatMap(c => r[c.k]))];
    const rows = apps.map(a => ({ pkg: a.pkg, label: a.label }))
      .concat(listed.filter(p => !inst.has(p)).map(p => ({ pkg: p, label: p, gone: true })))
      .sort((a, b) => (!!a.gone - !!b.gone) || (rf.has(b.pkg) - rf.has(a.pkg)) || (any(b.pkg) - any(a.pkg)) || a.label.localeCompare(b.label));   // not installed: last, under their own heading (owner 2026-11-13: the inline tag was easy to miss)
    const gone = rows.filter(a => a.gone).length;
    const count = () => { $("#bk-n").textContent = t("bank.n", new Set(cols.flatMap(c => r[c.k])).size); };
    count();
    // a table: the column names once in the sticky header, a bare checkbox per cell (owner 2026-11-11)
    list.innerHTML = rows.map((a, i) => `${a.gone && (i === 0 || !rows[i - 1].gone) ? `<div class="bksub" role="row"><span role="cell">${t("bank.goneH", gone)}</span></div>` : ""}<div class="bkr${a.gone ? " gone" : ""}" role="row" style="${gt}" data-q="${esc((a.label + " " + a.pkg).toLowerCase())}">
      <span class="bka" role="cell" title="${esc(a.pkg + (a.gone ? " · " + t("bank.notInst") : ""))}"${a.gone ? "" : ` data-pk="${esc(a.pkg)}" style="cursor:pointer"`}>${icon(a)}<span class="bkn">${esc(a.label)}${rf.has(a.pkg) ? `<small class="bkrf">${t("bank.rfTag")}</small>` : ""}${a.gone ? "" : `<small class="mute" style="display:block;word-break:break-all;user-select:all"${bankBox.pk.has(a.pkg) ? "" : " hidden"}>${esc(a.pkg)}</small>`}</span></span>
      ${cols.map((c, i) => `<span role="cell"><input type="checkbox" data-bank="${esc(a.pkg)}" data-k="${c.k}" ${sets[i].has(a.pkg) ? "checked" : ""} aria-label="${esc(c.h + ": " + a.label)}"></span>`).join("")}</div>`).join("");
    // tap an app name: its package name under it (hidden by default so the list stays easy to read; owner 2026-11-20)
    list.querySelectorAll("[data-pk]").forEach(n => n.onclick = () => { const p = n.dataset.pk, s = n.querySelector("small.mute");
      bankBox.pk.has(p) ? bankBox.pk.delete(p) : bankBox.pk.add(p); if (s) s.hidden = !bankBox.pk.has(p); });
    list.querySelectorAll("[data-bank]").forEach(c => c.onchange = () => {
      const key = c.dataset.k;
      const s = new Set(r[key]); c.checked ? s.add(c.dataset.bank) : s.delete(c.dataset.bank);
      r[key] = [...s]; changed(); count();
    });
    filt();
  };
  const fold = v => String(v).normalize("NFD").replace(/[\u0300-\u036f]/g, "").replace(/đ/g, "d").toLowerCase();   // "ngan hang" finds "Ngân hàng"
  const filt = () => { const q = fold(($("#bk-q").value || "").trim()); list.querySelectorAll("[data-q]").forEach(l => l.hidden = !!q && !fold(l.dataset.q).includes(q));
    const h = list.querySelector(".bksub"); if (h) h.hidden = !list.querySelector(".bkr.gone:not([hidden])"); };
  $("#bk-q").oninput = () => { bankBox.q = $("#bk-q").value; filt(); };   // kept across re-renders (each relay state redraws the tab)
  $("#bk-add").onclick = () => {
    const v = $("#bk-pkg").value.trim(), ok = /^[A-Za-z][\w]*(\.[A-Za-z_][\w]*)+$/.test(v) && v.length <= 200;
    $("#bk-err").hidden = ok; if (!ok) return;
    if (!r.accPause.includes(v)) { if (r.accPause.length >= 100) return; r.accPause = r.accPause.concat(v); changed(); }
    $("#bk-pkg").value = ""; fill();
  };
  // export / import (owner 2026-11-17: a family keeps its own list, moves it to another phone, shares it): the same shape as
  // the website list (website/data/bank-apps.json), so an exported list can also go there as is
  $("#bk-exp").onclick = () => {
    const txt = bankExport(r, cols), n = JSON.parse(txt).apps.length;
    const hand = () => { ask(t("bank.expHand"), t("close"), false, "", `<textarea id="bkTxt" rows="8" readonly style="width:100%;margin-bottom:12px;font:12px monospace">${esc(txt)}</textarea>`, null, t("bank.exp")); const a = $("#bkTxt"); if (a) a.select(); };
    if (!navigator.clipboard) return hand();
    navigator.clipboard.writeText(txt).then(() => toast("ok|" + t("bank.expDone", n)), hand);
  };
  $("#bk-imp").onclick = async () => {
    let txt = "";
    const p = ask(t("bank.impAsk"), t("bank.imp"), false, "", `<textarea id="bkTxt" rows="8" style="width:100%;margin-bottom:12px;font:12px monospace" placeholder='{"apps":[{"pkg":"com.VCB","acc":true}]}' aria-label="${esc(t("bank.imp"))}"></textarea>`);
    const a = $("#bkTxt"); if (a) { a.oninput = () => { txt = a.value; }; a.focus(); }
    if (!await p) return;
    const n = bankImport(r, cols, txt);
    if (n < 0) return toast("warn|" + t("bank.impBad"));
    if (n) changed();
    toast("ok|" + t("bank.impDone", n)); fill();
  };
  fill();
}
// {v, apps:[{pkg, name, acc, dev, tcp, vpn}]}: one row per app on any list
function bankExport(r, cols) {
  const names = new Map((st && st.apps || []).map(a => [a.pkg, a.label]));
  const pk = [...new Set(cols.flatMap(c => r[c.k] || []))].sort();
  const has = (k, p) => Array.isArray(r[k]) && r[k].includes(p);
  return JSON.stringify({ v: 1, apps: pk.map(p => ({ pkg: p, name: names.get(p) || p, acc: has("accPause", p), dev: has("devPause", p), tcp: has("tcpPause", p), vpn: has("vpnPause", p) })) }, null, 1);
}
// Adds what [txt] lists (export / website shape, {accPause:[..],..} rules shape, or bare package names = accessibility);
// returns how many boxes it ticked, -1 when nothing could be read. A column this phone lacks falls back (dev/tcp -> acc), VPN is skipped.
function bankImport(r, cols, txt) {
  const PKG = /^[A-Za-z][\w]*(\.[A-Za-z_][\w]*)+$/, want = [];
  let j = null; try { j = JSON.parse(txt); } catch {}
  const pkgOf = v => String(v || "").trim().split(/\s+/)[0];
  if (j && Array.isArray(j.apps)) j.apps.forEach(a => ["acc", "dev", "tcp", "vpn"].forEach(k => { if (a && a[k]) want.push([k, pkgOf(a.pkg)]); }));
  else if (j && typeof j === "object") [["accPause", "acc"], ["devPause", "dev"], ["tcpPause", "tcp"], ["vpnPause", "vpn"]].forEach(([f, k]) => (Array.isArray(j[f]) ? j[f] : []).forEach(p => want.push([k, pkgOf(p)])));
  else String(txt || "").split(/[\s,;]+/).forEach(p => want.push(["acc", p.trim()]));
  const ok = want.filter(([, p]) => PKG.test(p) && p.length <= 200);
  if (!ok.length) return -1;
  const have = new Set(cols.map(c => c.k)), col = { acc: "accPause", dev: have.has("devPause") ? "devPause" : "accPause", tcp: have.has("tcpPause") ? "tcpPause" : have.has("devPause") ? "devPause" : "accPause", vpn: have.has("vpnPause") ? "vpnPause" : "" };
  let n = 0;
  for (const [k, p] of ok) { const f = col[k]; if (!f || r[f].includes(p) || r[f].length >= 100) continue; r[f] = r[f].concat(p); n++; }
  return n;
}


// "Chặn thêm": one Device Owner note for every lock in the card that can't work here (was one note per switch)
// Factory reset protection: state.frp = unsupported | off | on | error (phone side), rules.frpIds = Google account IDs
function frpStatus(r) {
  const f = st.frp, n = (r.frpIds || []).length;
  return f === "unsupported" ? `${ic("info")} ${t("frp.unsup")}` : f === "error" ? `${ic("triangle-alert")} ${t("frp.err")}` : n && f === "on" ? `${ic("check")} ${t("frp.on", n)}` : n ? `${ic("clock")} ${t("frp.wait")}` : `${ic("info")} ${t("frp.off")}`;
}
function moreOwnerNote(r) {
  const w = [];
  if (isBasic() && r.noInstall) w.push(t("no.ni"));
  if (!canFeat("lockLocation") && !gateNote("lockLocation")) w.push(t("no.loc"));
  if (isBasic()) w.push(t("no.air"));
  if (!w.length) return "";
  let s = w.join(", "); try { s = new Intl.ListFormat(lang, { type: "conjunction" }).format(w); } catch {}
  return w.length === 1 ? needOwner(s) : `<p class="mute keep">${ic("lock")} ${t("needOwnerN", s)}</p>`;
}

// ---- calls (Calls.kt, docs/protocol.md "Calls"): rule calls {block, allow[]}, state calls[] + callsCap ----
const CALL_IC = { in: "phone-incoming", out: "phone-outgoing", missed: "phone-missed", rejected: "ban", blocked: "ban" };
function callsProblem(r) {   // why the rule does nothing yet: [key, tone] or null
  const c = st && st.callsCap;
  if (r.calls.block === "off" || !c) return null;
  return c.api === false ? ["calls.noApi", "bad"] : !c.screen ? ["calls.needRole", "warn"] : null;
}
function callsChip(r) {
  if (r.calls.block === "off") return [t("off")];
  const p = callsProblem(r);
  return [t("on") + " · " + t("calls.c." + r.calls.block), p ? p[1] : "ok"];
}
function callsBody(r) {
  const c = r.calls, cap = (st && st.callsCap) || {}, list = Array.isArray(st && st.calls) ? st.calls : [], p = callsProblem(r);
  const opt = (v, k) => `<option value="${v}" ${c.block === v ? "selected" : ""}>${t(k)}</option>`;
  const row = x => { const bl = x.type === "rejected" || x.type === "blocked", num = x.n || t("calls.hiddenNo");
    return `<div class="row" style="margin-top:6px;flex-wrap:nowrap"><span class="${bl ? "" : "mute"}">${ic(CALL_IC[x.type] || "phone")}</span><span class="sp" style="min-width:0;overflow-wrap:anywhere"><b>${esc(x.name || num)}</b>${x.name ? ` <span class="mute">${esc(x.n)}</span>` : ""}<br><span class="mute">${bl ? t("calls.t.blocked") + " · " : x.type === "missed" ? t("calls.t.missed") + " · " : ""}${esc(dtFull(+x.t || 0))}${+x.dur > 0 ? " · " + Math.ceil(+x.dur / 60) + " " + t("calls.min") : ""}</span></span></div>`; };
  return `    <select id="f-cblk" aria-label="${esc(t("calls.h"))}">${opt("off", "calls.off")}${opt("unknown", "calls.unknown")}${opt("hidden", "calls.hidden")}</select>
    <p class="mute">${ic("info")} ${t("calls.tip")}</p>
    ${p ? `<p>${ic("triangle-alert")} ${t(p[0])}</p>` : ""}
    <div id="f-callow" ${c.block === "unknown" ? "" : 'style="display:none"'}><b>${ic("check")} ${t("calls.allowH")}</b>
    ${c.allow.map((n, i) => `<div class="row" style="margin-top:6px"><span class="sp">${esc(n)}</span><button type="button" data-cdel="${i}" aria-label="${esc(t("calls.del"))}">${ic("x")}</button></div>`).join("")}
    ${c.allow.length < 30 ? `<div class="row" style="margin-top:8px"><input type="tel" id="f-cnum" inputmode="tel" autocomplete="off" placeholder="+84 912 345 678" style="flex:1;min-width:0" aria-label="${esc(t("calls.allowH"))}"><button type="button" id="f-cadd">${ic("plus")} ${t("calls.add")}</button></div>` : `<p class="mute">${t("calls.max")}</p>`}</div>
    <div style="margin-top:12px"><b>${ic("phone")} ${t("calls.recent")}</b>
    ${cap.log ? (list.length ? list.slice(0, 30).map(row).join("") : `<p class="mute">${t("calls.none")}</p>`) : `<p class="mute">${ic("info")} ${t("calls.noLog")}</p>`}</div>`;
}
function callsWire(r, $) {
  $("#f-cblk").onchange = e => { r.calls.block = e.target.value; changed(); render(); };
  const add = () => {
    const el = $("#f-cnum"), raw = (el.value || "").trim(), d = raw.replace(/\D/g, "");
    if (!raw) return;
    if (d.length < 3 || d.length > 15) { toast("warn|" + t("calls.bad")); return; }
    const key = n => { const x = n.replace(/\D/g, ""); return /^0084\d{11,12}$/.test(x) ? "0" + x.slice(4) : /^84\d{9,10}$/.test(x) ? "0" + x.slice(2) : x; };
    const v = (raw[0] === "+" ? "+" : "") + d;
    if (!r.calls.allow.some(n => key(n) === key(v)) && r.calls.allow.length < 30) { r.calls.allow.push(v); changed(); render(); }
  };
  $("#f-cadd").onclick = add;
  $("#f-cnum").onkeydown = e => { if (e.key === "Enter") { e.preventDefault(); add(); } };
  document.querySelectorAll("[data-cdel]").forEach(x => x.onclick = () => { r.calls.allow.splice(+x.dataset.cdel, 1); changed(); render(); });
}

// ---- Timetable = the one school schedule (owner 2026-11-23): the kid makes it on Kid Home (state `timetable`, bells
// resolved); by default it is only shown. The parent taps a period, a session (Sáng / Chiều) or a day to lock it: rules
// `ttLock.cells` ("1:am:0") are turned into ordinary schedules with `tt: true` (back-to-back periods = one window, the
// same window on several days = one schedule) at the bells of that moment (`ttLock.sig`): the kid changing the bells
// later never moves a lock; the page offers "update" instead.
const tt = (() => {
  const SS = ["am", "pm"], hm = m => String(Math.floor(m / 60)).padStart(2, "0") + ":" + String(m % 60).padStart(2, "0");
  const sigOf = x => JSON.stringify(x.bells || {});
  const n = (x, d, ss) => Math.min(((x.days[d] || {})[ss] || []).length, ((x.bells || {})[ss] || []).length);
  const cellsOf = (x, f) => { const o = []; for (const d of Object.keys(x.days)) for (const ss of SS) for (let i = 0; i < n(x, d, ss); i++) if (f(d, ss, i)) o.push(`${d}:${ss}:${i}`); return o; };
  function rebuild(r, x) {
    const on = new Set(r.ttLock.cells), wins = new Map();
    for (const d of Object.keys(x.days)) for (const ss of SS) {
      const b = x.bells[ss], m = n(x, d, ss);
      for (let i = 0; i < m; i++) {
        if (!on.has(`${d}:${ss}:${i}`)) continue;
        let j = i; while (j + 1 < m && on.has(`${d}:${ss}:${j + 1}`)) j++;
        const k = hm(b[i][0]) + "-" + hm(b[j][1]); if (!wins.has(k)) wins.set(k, []); wins.get(k).push(+d); i = j;
      }
    }
    r.schedules = r.schedules.filter(s => !s.tt).concat([...wins].map(([k, days]) => ({ name: t("sch.class"), on: true, days: [...new Set(days)].sort(), start: k.slice(0, 5), end: k.slice(6), tt: true })));
    r.ttLock = { cells: [...on], sig: sigOf(x) };
  }
  function html(r) {
    const x = st && st.timetable;
    if (!x || !x.days) return `<p class="mute">${ic("book-open")} ${t("tt.none")}</p>`;
    const on = new Set(r.ttLock.cells), ds = Object.keys(x.days).sort();
    const dn = d => t("wd")[+d - 1];
    let rows = `<tr><th></th>${ds.map(d => `<th><button type="button" data-ttd="${d}" aria-label="${esc(t("tt.day", dn(d)))}">${dn(d)}</button></th>`).join("")}</tr>`;
    for (const ss of SS) {
      const m = Math.max(0, ...ds.map(d => n(x, d, ss))); if (!m) continue;
      rows += `<tr><th colspan="${ds.length + 1}"><button type="button" class="tts" data-tts="${ss}">${ic("lock")} ${t("tt." + ss)}</button></th></tr>`;
      for (let i = 0; i < m; i++) rows += `<tr><th class="ttn">${i + 1}<small>${hm(x.bells[ss][i][0])}</small></th>${ds.map(d => {
        if (i >= n(x, d, ss)) return "<td></td>";
        const sub = x.days[d][ss][i] || "", k = `${d}:${ss}:${i}`, lk = on.has(k);
        return `<td><button type="button" data-ttc="${k}" class="${lk ? "lk" : ""} ${sub ? "" : "fr"}" aria-pressed="${lk}" title="${esc(sub || t("tt.freeP"))}">${esc(sub || "–")}</button></td>`;
      }).join("")}</tr>`;
    }
    const lks = r.schedules.filter(s => s.tt && s.on);
    const moved = r.ttLock.cells.length && r.ttLock.sig && r.ttLock.sig !== sigOf(x);
    return `<p class="mute">${t("tt.p")}</p><div class="tblw"><table class="ttg"><tbody>${rows}</tbody></table></div>
      <p class="mute">${lks.length ? ic("lock") + " " + t("tt.locked", lks.map(s => s.days.map(dn).join(", ") + " " + s.start + "–" + s.end).join("; ")) : t("tt.free")}</p>
      ${moved ? alertBox("warn", "triangle-alert", t("tt.moved") + ` <button type="button" id="ttUpd">${ic("refresh-cw")} ${t("tt.upd")}</button>`) : ""}
      ${r.schedules.some(s => !s.tt) ? `<h3 class="pth" style="margin-top:14px">${ic("clock")} <b>${t("tt.other")}</b></h3>` : ""}`;
  }
  function wire(r) {
    const x = st && st.timetable; if (!x || !x.days) return;
    const set = (keys, lock) => { const on = new Set(r.ttLock.cells); keys.forEach(k => lock ? on.add(k) : on.delete(k)); r.ttLock.cells = [...on]; rebuild(r, x); changed(); render(); };
    const flip = keys => set(keys, !keys.every(k => r.ttLock.cells.includes(k)));
    document.querySelectorAll("[data-ttc]").forEach(b => b.onclick = () => flip([b.dataset.ttc]));
    document.querySelectorAll("[data-ttd]").forEach(b => b.onclick = () => flip(cellsOf(x, d => d === b.dataset.ttd)));
    document.querySelectorAll("[data-tts]").forEach(b => b.onclick = () => flip(cellsOf(x, (d, ss) => ss === b.dataset.tts)));
    if ($("#ttUpd")) $("#ttUpd").onclick = () => { rebuild(r, x); changed(); render(); };
  }
  return { html, wire };
})();
