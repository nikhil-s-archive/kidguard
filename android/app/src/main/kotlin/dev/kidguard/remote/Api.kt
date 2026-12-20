package dev.kidguard

import android.graphics.Bitmap
import android.graphics.Canvas
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** The LAN API. The relay worker speaks the same /state, /rules, /cmd so the page works through both. */
class Api(private val g: Guard) {
    private val store = Store.of(g)

    /**
     * CORS for every /api/ path (docs/protocol.md "Several kids from one browser page"): the Origin is echoed only when
     * [Safety.corsOriginOk] (another KidGuard phone's page), never with Allow-Credentials. Auth stays the token.
     */
    fun handle(r: Req): Res {
        g.lanUsed()
        if (!r.path.startsWith("/api/")) return route(r)
        val origin = r.header("origin")?.takeIf { Safety.corsOriginOk(it) }
        if (r.method == "OPTIONS") {
            if (!Safety.hostOk(r.header("host"))) return Res.text("bad host", 403)
            val h = linkedMapOf("Vary" to "Origin")
            if (origin != null) {
                h["Access-Control-Allow-Origin"] = origin
                h["Access-Control-Allow-Methods"] = "GET, POST, PUT, DELETE"
                h["Access-Control-Allow-Headers"] = "X-KG-Token, X-KG-Name, Content-Type"
                h["Access-Control-Max-Age"] = "600"
                if (r.header("access-control-request-private-network") != null) h["Access-Control-Allow-Private-Network"] = "true"
            }
            return Res(204, "text/plain; charset=utf-8", ByteArray(0), h)
        }
        val res = route(r)
        val h = res.headers + ("Vary" to "Origin, Accept-Encoding") + (if (origin == null) emptyMap() else
            mapOf("Access-Control-Allow-Origin" to origin, "Access-Control-Expose-Headers" to "X-KG-Seq, X-KG-Age, X-KG-Err, X-KG-W, X-KG-H"))
        return Res(res.code, res.type, res.body, h, res.stream)
    }

    private fun route(r: Req): Res {
        if (!Safety.hostOk(r.header("host"))) return Res.text("bad host", 403)   // DNS rebinding
        if (r.method == "GET" && (r.path == "/" || r.path == "/index.html")) {
            return UiServe.res(g, r, "index.html", "text/html; charset=utf-8")
        }
        // UI pack (android/shared/UiPack.kt): what page is served, "it booted" ping, dev push of a signed pack (scripts/ui-push.sh).
        // All public like the page: a pack is trusted by its signature, never by who sends it; an older / unsigned / tampered one is refused.
        if (r.method == "GET" && r.path == "/ui/pack.json") return Res.json(UiServe.hub(g).info(BuildConfig.VERSION_NAME + " " + BuildConfig.VERSION_CODE).toString())
        if (r.method == "GET" && r.path == "/ui/ok") { r.query["v"]?.let { UiServe.hub(g).store.confirm(it) }; return Res(204, "text/plain", ByteArray(0)) }
        if (r.method == "POST" && r.path == "/ui/push") {
            val why = synchronized(UiServe) { UiServe.hub(g).push(r.body) }
            return if (why == null) Res.json("""{"ok":true}""") else Res.json(JSONObject().put("error", why).toString(), 400)
        }
        // the page's scripts + style (ui/assets/), public like the page itself
        if (r.method == "GET") Safety.uiAsset(r.path)?.let { (file, type) ->
            return try { UiServe.res(g, r, file, type) } catch (e: java.io.IOException) { Res.text("not found", 404) }
        }
        if (!r.path.startsWith("/api/")) return Res.text("not found", 404)
        val p = r.path.removePrefix("/api")
        when {
            // pairPin: this phone takes `newPin` at pairing (pairing without a PIN is refused while none is set)
            p == "/hello" -> return Res.json(JSONObject().put("id", store.id).put("pairing", store.pairCode() != null)
                .put("pin", store.rules.pinHash.isNotBlank()).put("pairPin", true).put("owner", Policy.isOwner(g)).put("mode", Basic.mode(g))
                // what basic mode still lacks, so the pair page names it (2026-11-19 owner: "not set up" said nothing)
                .put("miss", org.json.JSONArray(listOfNotNull("admin".takeIf { !Basic.adminActive(g) }, "acc".takeIf { !Acc.isOn(g) })))
                .apply { r.query["n"]?.takeIf { it.length in 16..64 }?.let { n -> put("proof", org.json.JSONArray(store.tokenHashes().map { LanName.proof(it, n) })) } }.toString())
            p == "/pair" && r.method == "POST" -> {
                val o = runCatching { JSONObject(r.text) }.getOrDefault(JSONObject())
                val t = store.tryPair(o.optString("code"), o.optString("pin").filter { it.isDigit() }, o.optString("newPin").trim())
                    ?: return Res.json(JSONObject().put("error", store.lastPairError).put("wait", store.pinLockLeft()).toString(),
                        when (store.lastPairError) { "wait", "pin locked" -> 429; "bad pin" -> 400; else -> 403 })
                // pending until the page uses the token (Store.commitPair), so a closed page leaves nothing half-done
                return Res.json(JSONObject().put("token", t).put("id", store.id).put("pinSet", true).toString())
            }
        }
        val token = listOf(r.header("x-kg-token"), r.query["k"]).firstOrNull { !it.isNullOrBlank() }
        val session = ParentSession.fromCookie(r.header("cookie"))   // on-device parent page (AdminActivity), never a paired token
        val ai = !ParentSession.valid(session) && !store.tokenOk(token) && store.aiOk(token)   // role "ai": AiScope
        if (ai && !AiScope.routeAllowed(r.method, p)) return Res.json("""{"error":"ai token: not allowed"}""", 403)
        if (!ai && !ParentSession.valid(session) && !store.tokenOk(token)) {
            if (!store.commitPair(token)) return Res.json("""{"error":"not paired"}""", 401)
            store.log(R.string.log_paired)
            g.kick()
        }
        if (token != null && !ai && !ParentSession.valid(session)) store.touchDevice(token, r.header("x-kg-name"))
        return when {
            // devices: the cached list, with the caller's own row marked self (a paired token only; the on-device session has none)
            p == "/state" -> Res.json(g.currentState().let { st -> if (ai) AiScope.state(st) else if (token == null || ParentSession.valid(session)) st else JSONObject(st.toString()).put("devices", store.devices(token)) }.toString())
            p == "/unpair" && r.method == "POST" -> {
                val o = runCatching { JSONObject(r.text) }.getOrDefault(JSONObject())
                val id = o.optString("id")
                // PIN-gated like the `unpair` command (CmdGate): a leaked link / the child must not remove parents
                when (store.checkCmdPin(o.optString("pin"), "unpair")) {
                    1, 2 -> {}
                    -1 -> return Res.json("""{"result":"failed: pin locked"}""", 429)
                    3 -> return Res.json("""{"result":"failed: pin needed"}""", 403)
                    else -> return Res.json("""{"result":"failed: pin"}""", 403)
                }
                if (store.unpair(id)) { g.kick(); Res.json("""{"result":"ok"}""") } else Res.json("""{"result":"no such device"}""", 404)
            }
            p == "/files" || p.startsWith("/files/") -> Files.api(g, r, p.removePrefix("/files"))   // shared folder only, Files.kt
            p.startsWith("/shot/") && r.method == "GET" -> Shot.file(g, p.removePrefix("/shot/"))   // wrong-PIN photo (Shot.kt)
                ?.let { Res(200, "image/jpeg", it.readBytes(), mapOf("Cache-Control" to "private, max-age=86400")) } ?: Res.json("""{"error":"no such photo"}""", 404)
            p.startsWith("/snap/") && r.method == "GET" -> {   // remote photo (Snap.kt): the jpg, 409 + reason when it failed, 404 while pending
                val fid = p.removePrefix("/snap/")
                if (r.query["thumb"] == "1") return RemoteSnap.thumb(g, fid)?.let { Res(200, "image/jpeg", it, mapOf("Cache-Control" to "private, max-age=3600")) } ?: Res.json("""{"error":"no such photo"}""", 404)
                RemoteSnap.file(g, fid)?.let { Res(200, "image/jpeg", it.readBytes(), mapOf("Cache-Control" to "no-store")) }
                    ?: RemoteSnap.error(g, fid)?.let { Res.json(JSONObject().put("error", it).toString(), 409) } ?: Res.json("""{"error":"pending"}""", 404)
            }
            p == "/snaps" && r.method == "GET" -> Res.json(RemoteSnap.api(g, r.query).toString())   // rule watch.cam: a page of the photo history
            p == "/sms" && r.method == "GET" -> Res.json(Sms.api(g, r.query).toString())   // rule watch.sms: a page of text messages
            p == "/chat" && r.method == "GET" -> Res.json(ChatPull.api(g, r.query).toString())   // family chat: a page of older messages
            p == "/notifs" && r.method == "GET" -> Res.json(NotifSync.api(g, r.query).toString())   // rule watch.notif: pull a page of recent notifications
            p == "/rules" && r.method == "PUT" -> {
                var body = JSONObject(r.text)
                if (ai) body = AiScope.lockRules(body, store.baseRules.toJson())   // an AI never changes the PIN or a protection switch
                var incoming = Rules.fromJson(body)
                if (!body.has("pin") && !body.has("pinHash")) incoming = incoming.copy(pinHash = store.baseRules.pinHash, pinSalt = store.baseRules.pinSalt)   // both: a salted hash without its salt never matches
                val rev = store.baseRules.rev + 1
                g.setRules(incoming.copy(rev = rev))
                Res.json(store.baseRules.toJson().also { it.put("pinSet", store.baseRules.pinHash.isNotEmpty()); it.remove("pinHash") }.toString())
            }
            p == "/cmd" && r.method == "POST" -> {
                val c = JSONObject(r.text)
                if (ai && !AiScope.cmdAllowed(c.optString("type"))) return Res.json("""{"error":"ai token: not allowed"}""", 403)
                if (c.optString("type") == "relay") {
                    val res = g.command(c)
                    // the relay link only after the command ran (a wrong / missing PIN must not hand it out)
                    // never the kid token (audit 2026-11-20): `mint: 1` says this phone gives a page its own relay token; the page
                    // asks for it with `mint: true` (only when it has none for this id): locked on the worker until the family PIN
                    Res.json(JSONObject().put("result", res).apply {
                        if (res != "ok") return@apply
                        put("id", store.relayId).put("url", store.relayUrl).put("mint", 1)
                        if (c.optBoolean("mint") && token != null && store.relayToken.isNotBlank()) {
                            val lan = Store.sha256(token)
                            val m = Relay.mint(Relay.base(store.relayUrl), store.relayId, store.relayToken, r.header("x-kg-name") ?: "", c.optString("kind"), store.relayPar().optString(lan))
                            if (m != null) { store.setRelayPar(token, m.second); put("token", m.first).put("own", 1) }
                        }
                    }.toString())
                } else {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val res = g.command(c)
                    android.util.Log.i("KG.perf", "cmd ${c.optString("type")} -> $res ${android.os.SystemClock.elapsedRealtime() - t0}ms${if (ParentSession.valid(session)) " (on-device)" else ""}")
                    Res.json(JSONObject().put("result", res).toString())
                }
            }
            p == "/screen" && r.query["stop"] == "1" -> { Acc.stopViewing(g); Res.json("""{"ok":true}""") }   // 0.9.60: parent pressed Stop
            p == "/screen" -> {
                val webp = r.query["fmt"] == "webp"
                val f = Acc.capture((r.query["max"]?.toIntOrNull() ?: 540).coerceIn(320, 1600), (r.query["q"]?.toIntOrNull() ?: 45).coerceIn(20, 90), webp)
                if (f == null) Res.json(JSONObject().put("error", Acc.lastError).toString(), 503)
                else Res(200, if (webp) "image/webp" else "image/jpeg", f.jpeg, mapOf("X-KG-W" to f.w.toString(), "X-KG-H" to f.h.toString()))
            }
            p == "/mjpeg" && r.method == "GET" -> {
                val maxSide = (r.query["max"]?.toIntOrNull() ?: 720).coerceIn(320, 1600)
                val q = (r.query["q"]?.toIntOrNull() ?: 66).coerceIn(20, 90)
                val maxBytes = (r.query["cap"]?.toIntOrNull() ?: 0).coerceIn(0, 512_000)
                val first = Acc.capture(maxSide, q, webp = false, maxBytes = maxBytes)
                if (first == null) Res.json(JSONObject().put("error", Acc.lastError).toString(), 503)
                else {
                    val ct = "multipart/x-mixed-replace; boundary=${LiveLogic.MJPEG_BOUNDARY}"
                    Res(200, ct, ByteArray(0), mapOf("Cache-Control" to "no-store", "X-Accel-Buffering" to "no"), stream = { out ->
                        mjpegStream(first, maxSide, q, maxBytes, out)
                    })
                }
            }
            p == "/screen-audio" && r.method == "GET" -> {
                val mode = "mic"
                if (Ring.active) Res.json("""{"error":"ringing"}""", 409)
                else if (MediaBusy.busy("scr")) Res.json("""{"error":"busy"}""", 409)
                else Res(200, "application/octet-stream", ByteArray(0), mapOf("Cache-Control" to "no-store"), stream = { out -> ScrAudio.pumpStream(g, mode, out) })
            }
            p == "/input" && r.method == "POST" -> Res.json(JSONObject().put("result",
                runCatching { Acc.input(JSONObject(r.text)) }.getOrDefault("bad input")).toString())
            p == "/device" -> Res.json(DeviceInfo.get(g, if (r.query["fresh"] == "1") DeviceLogic.FRESH_MS else DeviceLogic.TTL_MS).toString())   // "Máy" view, cached 60 s
            p == "/track" -> trackRes(r.query)
            p == "/stats" -> {   // screen time per day (kind `use`) + blocks / requests / battery, docs/protocol.md "Stats days"
                val today = HistLogic.dayKey(System.currentTimeMillis(), java.util.TimeZone.getDefault())
                HistDb.statsRange(g, r.query["from"] ?: "", r.query["to"] ?: today)?.let { Res.json(it.toString()) } ?: Res.json("""{"error":"bad range"}""", 400)
            }
            p == "/histexport" -> histExport(r.query)
            p == "/histimport" && r.method == "PUT" -> {
                val ins = r.input ?: return Res.json("""{"error":"no body"}""", 400)
                val o = HistDb.importFrom(g, ins, HistLogic.kinds(r.query["kinds"], HistLogic.EXPORT_KINDS))
                Res.json(o.toString(), if (o.has("error") && !o.has("added")) 400 else 200)
            }
            // Nhật ký: one local day of log lines + events from the 90-day history (docs/protocol.md "Log history")
            p == "/logday" -> HistDb.day(g, r.query["day"] ?: "")?.let { Res.json(it.toString()) } ?: Res.json("""{"error":"bad day"}""", 400)
            p == "/icon" -> icon(r.query["pkg"] ?: "")
            // LAN / Tailscale only: AAC mic stream (default), or chunked ADPCM (`mode=app|both`)
            p == "/listen" && r.method == "GET" -> {
                val mode = r.query["mode"]?.takeIf { it == "app" || it == "both" } ?: "mic"
                if (mode == "mic") {
                    val s = Listen.open(g)
                    if (s == null) Res.json(JSONObject().put("error", Listen.lastError).toString(), if (Listen.lastError == "busy") 409 else 503)
                    else Res(200, "audio/aac", ByteArray(0), stream = s::pump)
                } else {
                    val err = Listen.canAdpcm(g, mode)
                    if (err != null) Res.json(JSONObject().put("error", err).toString(), if (err == "busy") 409 else 503)
                    else Res(200, "application/octet-stream", ByteArray(0), mapOf("Cache-Control" to "no-store"), stream = { out -> Listen.pumpAdpcm(g, mode, out) })
                }
            }
            // WebRTC signaling without the relay (LanCall, docs/protocol.md "Call over LAN"): video call, listen, live camera
            p == "/call" && r.method == "GET" -> Res.json(LanCall.get(g, r.query).toString())
            p == "/call" && r.method == "POST" -> {
                val b = runCatching { JSONObject(r.text) }.getOrNull() ?: return Res.json("""{"error":"bad json"}""", 400)
                val (code, body) = LanCall.post(g, b, "")
                Res.json(body, code)
            }
            else -> Res.text("not found", 404)
        }
    }

    /** `/track`: `?from=&to=` ms, `?day=yyyy-MM-dd`, the old `?days=1..7`, or `?summary=1` (days with points + km). */
    private fun trackRes(q: Map<String, String>): Res {
        if (q["summary"] == "1") return Res.json(JSONObject().put("days", HistDb.trackDays(g)).toString())
        val now = System.currentTimeMillis()
        val (from, to) = q["day"]?.let { HistLogic.dayRange(it, java.util.TimeZone.getDefault()) ?: return Res.json("""{"error":"bad day"}""", 400) }
            ?: if (q["from"] != null || q["to"] != null) (q["from"]?.toLongOrNull() ?: 0L) to (q["to"]?.toLongOrNull() ?: Long.MAX_VALUE)
            else Usage.midnightAgo(((q["days"]?.toIntOrNull()) ?: 7).coerceIn(1, 7) - 1, now) to Long.MAX_VALUE
        val (a, cut) = HistDb.track(g, from, to, HistLogic.TRACK_ANSWER)
        return Res.json(JSONObject().put("track", a).apply { if (cut) put("cut", true) }.toString())
    }

    /** `GET /histexport?from=&to=&kinds=log,ev,trk,bat&fmt=json|gpx`: the backup file, streamed. */
    private fun histExport(q: Map<String, String>): Res {
        val gpx = q["fmt"] == "gpx"
        val kinds = if (gpx) listOf("trk") else HistLogic.kinds(q["kinds"], HistLogic.EXPORT_KINDS)
        if (kinds.isEmpty()) return Res.json("""{"error":"bad kinds"}""", 400)
        val from = q["from"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0L; val to = q["to"]?.toLongOrNull() ?: Long.MAX_VALUE
        return Res(200, if (gpx) "application/gpx+xml" else "application/json", ByteArray(0),
            mapOf("Content-Disposition" to "attachment; filename=" + (if (gpx) "kidguard-history.gpx" else "kidguard-history.json")),
            stream = { out -> HistDb.export(g, out, from, to, kinds, if (gpx) "gpx" else "json", store.id) })
    }

    /** Continuous push MJPEG stream over one HTTP socket (conflates unchanged frames, flushes immediately). */
    private fun mjpegStream(first: Acc.Frame, maxSide: Int, q: Int, maxBytes: Int, out: java.io.OutputStream) {
        var lastRef: Acc.Frame = first
        var lastSent = System.currentTimeMillis()
        try {
            out.write(LiveLogic.mjpegPart(first.w, first.h, first.jpeg))
            out.flush()
            while (!Thread.currentThread().isInterrupted) {
                val t0 = System.currentTimeMillis()
                val f = Acc.capture(maxSide, q, webp = false, maxBytes = maxBytes)
                if (f != null) {
                    val now = System.currentTimeMillis()
                    if (f !== lastRef || now - lastSent >= LiveLogic.RESEND_MS) {
                        out.write(LiveLogic.mjpegPart(f.w, f.h, f.jpeg))
                        out.flush()
                        lastRef = f
                        lastSent = now
                    }
                } else {
                    val err = Acc.lastError
                    if (err != "busy") {
                        if (err == "screen off" || err == "acc off") return
                        Thread.sleep(250)
                        continue
                    }
                }
                val gap = if (f == null && Acc.lastError == "busy") 20L else Acc.frameGapMs()
                val wait = (gap - (System.currentTimeMillis() - t0)).coerceAtLeast(1L)
                Thread.sleep(wait)
            }
        } catch (_: java.io.IOException) {
            // client closed stream or switched to P2P
        } catch (_: InterruptedException) {
        }
    }

    private val iconCache = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ByteArray>?) = size > 200 })   // access-ordered LRU of PNG bytes

    private fun icon(pkg: String): Res {
        iconCache[pkg]?.let { return Res(200, "image/png", it) }
        val d = runCatching { g.packageManager.getApplicationIcon(pkg) }.getOrNull() ?: return Res.text("no icon", 404)
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 96, 96); d.draw(Canvas(bmp))
        val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        val png = out.toByteArray(); iconCache[pkg] = png
        return Res(200, "image/png", png)
    }
}
