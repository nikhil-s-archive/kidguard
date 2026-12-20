package dev.kidguard.parent

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray

class LogicTest {
    private fun t(s: String) = Logic.encodeTarget(s)

    @Test fun targetRoundTrip() {
        assertEquals("http://192.168.1.5:8770", Logic.decodeTarget(t("http://192.168.1.5:8770")))
        assertEquals("https://kg.example.workers.dev", Logic.decodeTarget(t("https://kg.example.workers.dev")))
        assertEquals("http://kid-an.tail123.ts.net:8770", Logic.decodeTarget(t("http://kid-an.tail123.ts.net:8770")))
        assertEquals("https://a-b-c.example-relay.workers.dev", Logic.decodeTarget(t("https://a-b-c.example-relay.workers.dev")))
        val urlSafe = t("http://192.168.1.254:8770")
        assertEquals("http://192.168.1.254:8770", Logic.decodeTarget(urlSafe))
        assertEquals("https://my-kg-0.workers.dev", Logic.decodeTarget(t("https://my-kg-0.workers.dev")))
        assertFalse(Logic.encodeTarget("http://a:1").contains("="))
    }

    @Test fun targetRejects() {
        for (bad in listOf("ftp://a:1", "file:///etc/passwd", "http://", "http://a/b", "http://a:8770/x", "http://u@a:1", "http://a:99999",
            "http://a:", "http://a b:1", "javascript:alert(1)", "http://a:1?x=1", "http://-bad:1"))
            assertNull(bad, Logic.decodeTarget(t(bad)))
        assertNull(Logic.decodeTarget(""))
        assertNull(Logic.decodeTarget("!!!notbase64"))
        assertNull(Logic.decodeTarget("a".repeat(400)))
    }

    @Test fun kidPath() {
        val p = Logic.parseKidPath("/k/${t("http://10.0.0.2:8770")}/api/state")
        assertEquals("http://10.0.0.2:8770" to "/api/state", p)
        assertNull(Logic.parseKidPath("/k/${t("gopher://x")}/api/state"))
        assertNull(Logic.parseKidPath("/k/${t("http://10.0.0.2:8770")}"))
        assertNull(Logic.parseKidPath("/x/abc/def"))
    }

    @Test fun uiAsset() {
        assertEquals("assets/core.js" to "text/javascript; charset=utf-8", Logic.uiAsset("/assets/core.js"))
        assertEquals("assets/style.css" to "text/css; charset=utf-8", Logic.uiAsset("/assets/style.css"))
        assertEquals("assets/i18n-en.js" to "text/javascript; charset=utf-8", Logic.uiAsset("/assets/i18n-en.js"))
        assertEquals("assets/core.js" to "text/javascript; charset=utf-8", Logic.uiAsset("/ui/core.js"))
        assertEquals("assets/style.css" to "text/css; charset=utf-8", Logic.uiAsset("/ui/style.css"))
        listOf("/assets/../index.html", "/assets/a/b.js", "/assets/x.html", "/assets/core.js/", "/assets/-x.js",
            "/ui/../index.html", "/ui/a/b.js", "/ui/x.html", "/app/history/days", "/ui/core.js/", "/ui/-x.js")
            .forEach { assertNull(it, Logic.uiAsset(it)) }
    }

    @Test fun statePaths() {
        assertTrue(Logic.isStatePath("GET", "/api/state"))
        assertTrue(Logic.isStatePath("GET", "/c/0123456789abcdef/state"))
        assertFalse(Logic.isStatePath("POST", "/api/state"))
        assertFalse(Logic.isStatePath("GET", "/api/rules"))
        assertFalse(Logic.isStatePath("GET", "/c/xyz/state"))
        assertEquals("/api/state", Logic.normRest("api/state"))
        assertEquals("/api/state", Logic.normRest("/api/state"))
    }

    // INCIDENT 2026-11-17: relay killed by Cloudflare (every answer "error code: 1101"), the page said "lost connection"
    @Test fun whyNamesTheFailingSide() {
        assertEquals("net", Logic.why(null, null))
        assertEquals("cf:1101", Logic.why(500, "error code: 1101".toByteArray()))
        assertEquals("cf:1042", Logic.why(503, "<html>Error code: 1042</html>".toByteArray()))
        assertEquals("http:502", Logic.why(502, "{\"error\":\"x\"}".toByteArray()))
    }

    @Test fun cacheFallback() {
        assertTrue(Logic.useCache(null, true))
        assertTrue(Logic.useCache(502, false))
        assertTrue(Logic.useCache(500, false))
        assertFalse(Logic.useCache(200, false))
        assertFalse(Logic.useCache(401, false))
        assertFalse(Logic.useCache(404, false))
    }

    private val now = 1_800_000_000_000L
    private fun seen(vararg r: Pair<String, Int>, ok: Boolean = true, act: Long = now) = Logic.Seen(ok, r.toList(), act)

    @Test fun firstLookOnlyRecords() {
        val o = Logic.evaluate("An", seen("a" to 30), Logic.NotifyState(), now, tr = TestTr.VI)
        assertTrue(o.events.isEmpty())
        assertTrue(o.state.init && "a" in o.state.seenIds)
    }

    @Test fun requestNotifiedOnce() {
        var st = Logic.evaluate("An", seen("a" to 30), Logic.NotifyState(), now, tr = TestTr.VI).state
        val o1 = Logic.evaluate("An", seen("a" to 30, "b" to 15), st, now, tr = TestTr.VI)
        assertEquals(listOf("An xin thêm 15 phút"), o1.events.map { it.text })
        val o2 = Logic.evaluate("An", seen("a" to 30, "b" to 15), o1.state, now, tr = TestTr.VI)
        assertTrue(o2.events.isEmpty())
        // survives JSON persistence
        val o3 = Logic.evaluate("An", seen("a" to 30, "b" to 15), Logic.NotifyState.fromJson(o1.state.toJson()), now, tr = TestTr.VI)
        assertTrue(o3.events.isEmpty())
    }

    @Test fun lostNotifiedOnceThenResets() {
        val base = Logic.NotifyState(init = true)
        val o1 = Logic.evaluate("An", seen(act = now - 31 * 60_000), base, now, tr = TestTr.VI)
        assertEquals(listOf("Máy của An offline từ " + Logic.hhmm(now - 31 * 60_000)), o1.events.map { it.text })
        assertTrue(Logic.evaluate("An", seen(act = now - 40 * 60_000), o1.state, now, tr = TestTr.VI).events.isEmpty())
        val back = Logic.evaluate("An", seen(act = now), o1.state, now, tr = TestTr.VI)
        assertFalse(back.state.lost)
        assertEquals(listOf("lost"), back.clear)   // the "offline since" notice is dismissed when the phone is back
        assertEquals(1, Logic.evaluate("An", seen(act = now - 31 * 60_000), back.state, now, tr = TestTr.VI).events.size)
    }

    @Test fun lostIsSilentAtBedtime() {
        val o = Logic.evaluate("An", Logic.Seen(true, emptyList(), now - 40 * 60_000, bedtime = true), Logic.NotifyState(init = true), now, tr = TestTr.VI)
        assertTrue(o.events.isEmpty()); assertFalse(o.state.lost)
        // still unreachable 13 h after the last contact: the notice fires once
        val late = Logic.evaluate("An", Logic.Seen(true, emptyList(), now - 13 * 3600_000L, bedtime = true), o.state, now, tr = TestTr.VI)
        assertEquals(1, late.events.size); assertTrue(late.state.lost)
    }

    @Test fun oldSosFiresAfterFirstLookButNotOnIt() {
        val old = now - 20 * 3600_000L
        val seen = Logic.Seen(true, emptyList(), now, sos = listOf("x1" to old))
        assertEquals(listOf("sos:x1"), Logic.evaluate("An", seen, Logic.NotifyState(init = true), now, tr = TestTr.VI).events.map { it.key })
        assertTrue(Logic.evaluate("An", seen, Logic.NotifyState(init = false), now, tr = TestTr.VI).events.isEmpty())
        val ancient = Logic.Seen(true, emptyList(), now, sos = listOf("x2" to now - 49 * 3600_000L))
        assertTrue(Logic.evaluate("An", ancient, Logic.NotifyState(init = true), now, tr = TestTr.VI).events.isEmpty())
    }

    @Test fun appRequestEvent() {
        val o = Logic.evaluate("An", Logic.Seen(true, listOf("r1" to 0), now, appReqs = mapOf("r1" to "YouTube")), Logic.NotifyState(init = true), now, tr = TestTr.VI)
        assertEquals(listOf("An xin mở YouTube"), o.events.map { it.text }); assertTrue(o.events[0].app)
    }

    @Test fun grantRulesFollowsNowWhy() {
        val r = org.json.JSONObject("""{"dailyMin":60,"pinSet":true,"bonus":{"day":"2026-11-13","min":10}}""")
        for (why in listOf(null, "", "daily")) {
            val o = Logic.grantRules(r, why, "2026-11-13", 1_000_000L, 15)
            assertEquals(25, o.getJSONObject("bonus").getInt("min")); assertFalse(o.has("passUntil")); assertFalse(o.has("pinSet"))
        }
        for (why in listOf("bedtime", "schedule", "paused", "pass")) {
            val o = Logic.grantRules(r, why, "2026-11-13", 1_000_000L, 15)
            assertEquals(1_000_000L + 900_000L, o.getLong("passUntil")); assertEquals(10, o.getJSONObject("bonus").getInt("min"))
        }
        // a pass still running extends from its end, not from now
        val r2 = org.json.JSONObject(r.toString()).put("passUntil", 5_000_000L)
        assertEquals(5_900_000L, Logic.grantRules(r2, "pass", "2026-11-13", 1_000_000L, 15).getLong("passUntil"))
    }

    @Test fun approveAppRules() {
        val r = org.json.JSONObject("""{"blocked":["a.b","c.d"],"approved":["x.y"],"pinHash":"h"}""")
        val o = Logic.approveAppRules(r, "a.b")
        assertEquals(setOf("a.b", "x.y"), (0 until o.getJSONArray("approved").length()).map { o.getJSONArray("approved").getString(it) }.toSet())
        assertEquals(listOf("c.d"), (0 until o.getJSONArray("blocked").length()).map { o.getJSONArray("blocked").getString(it) })
        assertFalse(o.has("pinHash"))
    }

    @Test fun accessibilityOffNotifiedOncePerTransition() {
        val base = Logic.NotifyState(init = true)
        val off = Logic.Seen(true, emptyList(), now, accOff = true)
        val o1 = Logic.evaluate("An", off, base, now, tr = TestTr.VI)
        assertEquals(listOf("An đã tắt Trợ năng của KidGuard: app không bị chặn nữa"), o1.events.map { it.text })
        assertTrue(Logic.evaluate("An", off, o1.state, now, tr = TestTr.VI).events.isEmpty())
        // a failed fetch keeps the flag; turning it back on re-arms
        val failed = Logic.evaluate("An", seen(ok = false), o1.state, now, tr = TestTr.VI)
        assertTrue(failed.state.accOff)
        val on = Logic.evaluate("An", seen(), o1.state, now, tr = TestTr.VI)
        assertFalse(on.state.accOff)
        assertEquals(1, Logic.evaluate("An", off, on.state, now, tr = TestTr.VI).events.size)
        assertTrue(Logic.NotifyState.fromJson(o1.state.toJson()).accOff)
    }

    @Test fun fetchFailureNeedsThirtyMinutes() {
        val f = seen(ok = false, act = 0)
        val o1 = Logic.evaluate("An", f, Logic.NotifyState(init = true), now, tr = TestTr.VI)
        assertTrue(o1.events.isEmpty()); assertEquals(now, o1.state.failSince)
        val o2 = Logic.evaluate("An", f, o1.state, now + 29 * 60_000, tr = TestTr.VI)
        assertTrue(o2.events.isEmpty())
        val o3 = Logic.evaluate("An", f, o2.state, now + 31 * 60_000, tr = TestTr.VI)
        assertEquals(1, o3.events.size)
        assertTrue(Logic.evaluate("An", f, o3.state, now + 50 * 60_000, tr = TestTr.VI).events.isEmpty())
        val ok = Logic.evaluate("An", seen(act = now + 60 * 60_000), o3.state, now + 60 * 60_000, tr = TestTr.VI)
        assertFalse(ok.state.lost); assertEquals(0L, ok.state.failSince)
    }

    @Test fun parseKids() {
        val j = """[{"name":"An","target":"http://10.0.0.2:8770","via":"lan","id":"x","token":"tk"},
            {"name":"Bad","target":"ftp://x","via":"lan"},{"name":"R","target":"https://w.dev","via":"relay","id":"0123456789abcdef","token":"t"}]"""
        assertEquals(listOf("An", "R"), Logic.parseKids(j).map { it.name })
        assertTrue(Logic.parseKids("garbage").isEmpty())
    }

    // ---- history pruning ----
    private val MB = 1024L * 1024

    @Test fun retention() {
        val days = listOf("2026-11-06", "2026-11-05", "2026-10-08", "2026-10-07", "2026-01-01")
        assertTrue(Logic.retentionDrop(days, 0, "2026-11-06").isEmpty())            // unlimited
        // 30 days = today and the 29 before (oldest kept 2026-10-08)
        assertEquals(setOf("2026-10-07", "2026-01-01"), Logic.retentionDrop(days, 30, "2026-11-06").toSet())
        assertTrue(Logic.retentionDrop(days, 365, "2026-11-06").isEmpty())
    }

    @Test fun storageGuard() {
        val days = (1..20).map { "2026-10-%02d".format(it) to 10 * MB }
        assertTrue(Logic.storageDrop(days, 500 * MB).isEmpty())                     // enough space
        // 195 MB free, need 200: dropping the oldest day (10 MB) is enough
        assertEquals(listOf("2026-10-01"), Logic.storageDrop(days, 195 * MB))
        // 150 MB free: 5 days
        assertEquals((1..5).map { "2026-10-%02d".format(it) }, Logic.storageDrop(days, 150 * MB))
        // nothing helps: stop at 7 days left (drop 13)
        val d = Logic.storageDrop(days, 0)
        assertEquals(13, d.size); assertEquals("2026-10-13", d.last())
        assertTrue(Logic.storageDrop(days.take(7), 0).isEmpty())                     // only 7 left: never delete
    }

    @Test fun sosNotifiesOnceEvenOnFirstLook() {
        val s = Logic.Seen(true, emptyList(), now, listOf("x1" to now - 60_000, "old" to now - 7 * 3600_000L))
        val o1 = Logic.evaluate("An", s, Logic.NotifyState(), now, tr = TestTr.VI)
        assertEquals(listOf("sos:x1"), o1.events.map { it.key })
        assertTrue(o1.events[0].text.startsWith("An bấm SOS lúc "))
        val o2 = Logic.evaluate("An", s, o1.state, now + 60_000, tr = TestTr.VI)
        assertTrue(o2.events.isEmpty())
    }

    @Test fun dayKeyAndOrder() {
        assertEquals("2026-11-06", Logic.dayKey(java.time.LocalDate.of(2026, 11, 6).atTime(12, 0).atZone(java.time.ZoneId.of("UTC")).toInstant().toEpochMilli(), java.time.ZoneId.of("UTC")))
    }

    @Test fun pushEventMapsAndDedupes() {
        val kids = Logic.parseKids("""[{"name":"An","target":"https://w.example.dev","via":"relay","id":"0123456789abcdef","token":"t"},
            {"name":"Bo","target":"http://192.168.1.5:8770","via":"lan","id":"","token":"t"}]""")
        val none = { _: Logic.KidCfg -> Logic.NotifyState() }
        val sos = Logic.pushEvent(kids, mapOf("kind" to "sos", "kid" to "0123456789abcdef", "eid" to "s:a1", "t" to "0"), none, tr = TestTr.VI)!!
        assertEquals("An", sos.first.name); assertEquals("sos:a1", sos.second.key)
        val req = Logic.pushEvent(kids, mapOf("kind" to "req", "kid" to "0123456789abcdef", "eid" to "r:q9", "min" to "30"), none, tr = TestTr.VI)!!
        assertEquals("req:q9", req.second.key); assertEquals("An xin thêm 30 phút", req.second.text)
        // same keys as the background check -> same notification id; already seen -> nothing
        val seen = { _: Logic.KidCfg -> Logic.NotifyState(setOf("s:a1", "q9")) }
        assertNull(Logic.pushEvent(kids, mapOf("kind" to "sos", "kid" to "0123456789abcdef", "eid" to "s:a1"), seen, tr = TestTr.VI))
        assertNull(Logic.pushEvent(kids, mapOf("kind" to "req", "kid" to "0123456789abcdef", "eid" to "r:q9"), seen, tr = TestTr.VI))
        assertNull(Logic.pushEvent(kids, mapOf("kind" to "sos", "kid" to "ffffffffffffffff", "eid" to "s:a1"), none, tr = TestTr.VI))
        assertNull(Logic.pushEvent(kids, mapOf("kind" to "zap", "kid" to "0123456789abcdef", "eid" to "s:a1"), none, tr = TestTr.VI))
        assertEquals(setOf("x", "q9"), Logic.withSeen(Logic.NotifyState(setOf("x")), Logic.seenIdOf("r:q9")!!).seenIds)
        // what the check stores must match what the push marks, or both would notify
        val after = Logic.evaluate("An", Logic.Seen(true, listOf("q9" to 30), System.currentTimeMillis(), listOf("a1" to System.currentTimeMillis())),
            Logic.NotifyState(setOf("s:a1", "q9"), init = true), System.currentTimeMillis(), tr = TestTr.VI)
        assertTrue(after.events.isEmpty())
    }

    // INCIDENT 2026-11-16: a LAN / Tailscale kid that also syncs to a relay never registered for push, alerts waited 15-30 min
    @Test fun lanKidWithRelayGetsPush() {
        val kids = Logic.parseKids("""[{"name":"An","target":"http://100.79.1.2:8770","via":"lan","id":"a","token":"t",
            "relay":{"url":"https://w.example.dev","id":"1192bfcfe4062905","token":"rt"}},
            {"name":"Bo","target":"http://192.168.1.5:8770","via":"lan","id":"b","token":"t"}]""")
        assertEquals(Triple("https://w.example.dev", "1192bfcfe4062905", "rt"), Logic.pushRoute(kids[0]))
        assertNull(Logic.pushRoute(kids[1]))
        assertEquals("An", Logic.pushCheckKid(kids, mapOf("kind" to "ev", "kid" to "1192bfcfe4062905"))?.name)
        assertEquals("An", Logic.pushEvent(kids, mapOf("kind" to "sos", "kid" to "1192bfcfe4062905", "eid" to "s:a1"), { Logic.NotifyState() }, tr = TestTr.VI)?.first?.name)
        assertNull(Logic.pushKid(kids, ""))
    }

    @Test fun allowedRequestOnlySavedTargetsOrPairing() {
        val kids = """[{"name":"An","target":"http://192.168.1.5:8770","via":"lan","id":"a","token":"t"},{"name":"Bo","target":"https://r.example.workers.dev","via":"relay","id":"0123456789abcdef","token":"t"}]"""
        assertTrue(Logic.allowedRequest(kids, "http://192.168.1.5:8770", "POST", "/api/rules"))
        assertTrue(Logic.allowedRequest(kids, "https://r.example.workers.dev", "GET", "/c/0123456789abcdef/state"))
        assertFalse(Logic.allowedRequest(kids, "http://10.0.0.1:80", "GET", "/api/state"))
        assertFalse(Logic.allowedRequest(kids, "https://evil.example", "GET", "/api/hello"))
        assertTrue(Logic.allowedRequest(kids, "http://10.0.0.9:8770", "GET", "/api/hello"))
        assertTrue(Logic.allowedRequest("[]", "http://10.0.0.9:8770", "POST", "/api/pair"))
        assertFalse(Logic.allowedRequest("[]", "http://10.0.0.9:8770", "POST", "/api/rules"))
        // pair from anywhere: only the default relay's /p/ calls, nothing else
        assertTrue(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "POST", "/p/inv"))
        assertTrue(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "POST", "/p/123456/join"))
        assertTrue(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "GET", "/p/123456/result"))
        assertTrue(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "GET", "/p/0123456789abcdef/result"))
        assertFalse(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "GET", "/p/123456"))          // the phone's poll is not the parent's
        assertFalse(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "POST", "/p/123456/reply"))
        assertFalse(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "POST", "/p/123456/result"))
        assertFalse(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "GET", "/c/0123456789abcdef/state"))
        // own relay (2026-11-20): any https relay's /p/ pairing calls, nothing else; never over http
        assertTrue(Logic.allowedRequest("[]", "https://kidguard.me.workers.dev", "POST", "/p/123456/join"))
        assertFalse(Logic.allowedRequest("[]", "https://kidguard.me.workers.dev", "GET", "/c/0123456789abcdef/state"))
        assertFalse(Logic.allowedRequest("[]", "http://evil.example", "POST", "/p/inv"))
        assertTrue(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "POST", "/auth/login"))
        assertTrue(Logic.allowedRequest("[]", Logic.DEFAULT_RELAY, "GET", "/auth/kids"))
        assertFalse(Logic.allowedRequest("[]", "http://evil.example", "POST", "/auth/login"))
    }

    @Test fun lanKidRelayFallbackAllowed() {
        val kids = """[{"name":"An","target":"http://192.168.1.5:8770","via":"lan","id":"a","token":"t","relay":{"url":"https://r.example.workers.dev","id":"0123456789abcdef","token":"x"}},{"name":"Bo","target":"http://192.168.1.6:8770","via":"lan","id":"b","token":"t","relay":{"url":"http://plain.example"}}]"""
        assertTrue(Logic.allowedRequest(kids, "https://r.example.workers.dev", "GET", "/c/0123456789abcdef/state"))
        assertFalse(Logic.allowedRequest(kids, "http://plain.example", "GET", "/c/b/state"))   // relay must be https
        assertEquals("https://r.example.workers.dev", Logic.parseKids(kids)[0].relay)
    }

    @Test fun lanFailuresIgnoredOffWifi() {
        assertFalse(Logic.failCounts("lan", false)); assertTrue(Logic.failCounts("lan", true)); assertTrue(Logic.failCounts("relay", false))
        val f = Logic.Seen(false, emptyList(), 0)
        val s0 = Logic.NotifyState(init = true, failSince = 0L)
        val o = Logic.evaluate("An", f, s0, now + 60 * 60_000, failCounts = false, tr = TestTr.VI)
        assertTrue(o.events.isEmpty()); assertEquals(0L, o.state.failSince)
    }

    @Test fun pushWithoutTimeUsesNow() {
        val kids = listOf(Logic.KidCfg("An", "https://r.example", "relay", "0123456789abcdef", "t"))
        val e = Logic.pushEvent(kids, mapOf("kind" to "sos", "kid" to "0123456789abcdef", "eid" to "s:a1"), { Logic.NotifyState() }, 1_700_000_000_000L, tr = TestTr.VI)!!
        assertEquals("An bấm SOS lúc " + Logic.hhmm(1_700_000_000_000L), e.second.text)
    }

    private fun evs(vararg e: Pair<String, String>, t: Long = now - 60_000) = e.map { Logic.Ev(it.first, it.second, t) }
    private fun seenEv(e: List<Logic.Ev>) = Logic.Seen(true, emptyList(), now, emptyList(), e)

    @Test fun eventsFirstLookOnlyRecordsThenNotifyOnce() {
        val o0 = Logic.evaluate("An", seenEv(evs("e1" to "Đã đến Nhà")), Logic.NotifyState(init = true, evInit = false), now, tr = TestTr.VI)
        assertTrue(o0.events.isEmpty())   // also for a kid that already had init=true before events existed
        assertTrue(o0.state.evInit && "e:e1" in o0.state.seenIds)
        val o1 = Logic.evaluate("An", seenEv(evs("e1" to "Đã đến Nhà", "e2" to "Pin còn 14%")), o0.state, now, tr = TestTr.VI)
        assertEquals(listOf("ev:e2"), o1.events.map { it.key })
        assertEquals("An: Pin còn 14%", o1.events[0].text)
        val o2 = Logic.evaluate("An", seenEv(evs("e1" to "Đã đến Nhà", "e2" to "Pin còn 14%")), Logic.NotifyState.fromJson(o1.state.toJson()), now, tr = TestTr.VI)
        assertTrue(o2.events.isEmpty())
    }

    @Test fun staleEventsAreRecordedNotShown() {
        val st = Logic.NotifyState(init = true, evInit = true)
        val o = Logic.evaluate("An", seenEv(evs("old" to "Đã rời Nhà", t = now - 7 * 3600_000L)), st, now, tr = TestTr.VI)
        assertTrue(o.events.isEmpty())
        assertTrue("e:old" in o.state.seenIds)
    }

    @Test fun eventIdsDontClashWithRequests() {
        val st = Logic.NotifyState(setOf("x"), init = true, evInit = true)   // request id "x" already seen
        val o = Logic.evaluate("An", seenEv(evs("x" to "Đã cài Game")), st, now, tr = TestTr.VI)
        assertEquals(1, o.events.size)
    }

    @Test fun pushEvCheckKid() {
        val kids = listOf(Logic.KidCfg("An", "https://r.dev", "relay", "0123456789abcdef", "tok"), Logic.KidCfg("Bo", "http://10.0.0.2:8770", "lan", "ffff", "t"))
        assertEquals("An", Logic.pushCheckKid(kids, mapOf("kind" to "ev", "kid" to "0123456789abcdef", "eid" to "e:abc"))?.name)
        assertNull(Logic.pushCheckKid(kids, mapOf("kind" to "ev", "kid" to "ffff")))   // LAN kids have no push
        assertNull(Logic.pushCheckKid(kids, mapOf("kind" to "sos", "kid" to "0123456789abcdef")))
        assertNull(Logic.pushEvent(kids, mapOf("kind" to "ev", "kid" to "0123456789abcdef", "eid" to "e:abc"), { Logic.NotifyState() }, tr = TestTr.VI))   // not a notification by itself
    }

    @Test fun checkinEventGetsOwnKeyAndLocation() {
        val now = 10_000_000L
        val fix = Logic.Loc(21.0, 105.0, now - 1000)
        val evs = listOf(Logic.Ev("c1", "Con báo: đã tới nơi", now - 5000, "checkin", fix), Logic.Ev("z1", "Đã đến Nhà", now - 5000, "zoneIn"))
        val o = Logic.evaluate("An", Logic.Seen(true, emptyList(), now, events = evs), Logic.NotifyState(init = true, evInit = true), now, tr = TestTr.VI)
        val ci = o.events.single { it.key == "ci:c1" }
        assertEquals("An: Con báo: đã tới nơi", ci.text); assertEquals(fix, ci.loc)
        assertTrue(o.events.any { it.key == "ev:z1" && it.loc == null })
        assertTrue("e:c1" in o.state.seenIds)
    }

    @Test fun filesPathsAreTheOnlyStreamedOnes() {
        for (r in listOf("/api/files", "/api/files/ab12", "/c/x1/file", "/c/x1/file?fid=a&i=0")) assertTrue(r, Logic.isFilesPath(r))
        for (r in listOf("/api/filesx", "/api/state", "/c/x1/cmd", "/c/x1/file/y", "/api/pair")) assertFalse(r, Logic.isFilesPath(r))
    }

    @Test fun phoneContentTypeIsAllowListed() {
        assertEquals("application/json; charset=utf-8", Logic.safeType("application/json; charset=utf-8"))
        assertEquals("Image/JPEG", Logic.safeType("Image/JPEG"))
        assertEquals("multipart/x-mixed-replace; boundary=kgframe", Logic.safeType("multipart/x-mixed-replace; boundary=kgframe"))
        assertEquals("application/octet-stream", Logic.safeType("text/html; charset=utf-8"))
        assertEquals("application/octet-stream", Logic.safeType("image/svg+xml"))
        assertEquals("application/octet-stream", Logic.safeType("application/xhtml+xml"))
        assertEquals("application/octet-stream", Logic.safeType(null))
        assertEquals("application/octet-stream", Logic.safeType(""))
    }

    // INCIDENT 2026-11-16 (Poco): "accessibility off" stayed in the shade after the pause ended and the service was back.
    // Sequence: event posted with key accoff -> next check the phone no longer lists accoff -> the notification is cleared.
    @Test fun accOffNoticeClearedOnceThePhoneSaysItIsBack() {
        val ev = Logic.Ev("e1", "Dịch vụ trợ năng đang tắt", now - 1000, "tamper", key = "accoff")
        val off = Logic.Seen(true, emptyList(), now, emptyList(), listOf(ev), accOff = true, tamperOn = setOf("accoff"))
        val o1 = Logic.evaluate("Con", off, Logic.NotifyState(init = true, evInit = true), now, tr = TestTr.VI)
        assertEquals(listOf("ev:e1"), o1.events.map { it.key })   // one notice (no second parent-made "acc" one)
        assertTrue(o1.clear.isEmpty())
        val st1 = Logic.NotifyState.fromJson(o1.state.toJson())   // survives storage
        assertEquals(mapOf("ev:e1" to "t:accoff"), st1.open)
        // still off: stays
        assertTrue(Logic.evaluate("Con", off, st1, now + 60_000, tr = TestTr.VI).clear.isEmpty())
        // back on: cleared once, then forgotten
        val on = Logic.Seen(true, emptyList(), now, emptyList(), listOf(ev), accOff = false, tamperOn = emptySet())
        val o2 = Logic.evaluate("Con", on, st1, now + 120_000, tr = TestTr.VI)
        assertEquals(listOf("ev:e1"), o2.clear)
        assertTrue(o2.events.isEmpty())
        assertTrue(Logic.evaluate("Con", on, o2.state, now + 180_000, tr = TestTr.VI).clear.isEmpty())
    }

    @Test fun answeredRequestAndAckedSosNoticesAreCleared() {
        val s0 = Logic.Seen(true, listOf("r1" to 15), now, sos = listOf("x1" to now))
        val o1 = Logic.evaluate("Con", s0, Logic.NotifyState(init = true), now, tr = TestTr.VI)
        assertEquals(setOf("req:r1", "sos:x1"), o1.events.map { it.key }.toSet())
        val o2 = Logic.evaluate("Con", Logic.Seen(true, emptyList(), now), o1.state, now + 60_000, tr = TestTr.VI)
        assertEquals(setOf("req:r1", "sos:x1"), o2.clear.toSet())
    }

    @Test fun olderPhoneWithoutTamperOnKeepsItsNotices() {
        val ev = Logic.Ev("e1", "x", now - 1000, "tamper", key = "accoff")
        val o1 = Logic.evaluate("Con", Logic.Seen(true, emptyList(), now, emptyList(), listOf(ev)), Logic.NotifyState(init = true, evInit = true), now, tr = TestTr.VI)
        assertTrue(Logic.evaluate("Con", Logic.Seen(true, emptyList(), now, emptyList(), listOf(ev)), o1.state, now + 60_000, tr = TestTr.VI).clear.isEmpty())
    }

    @Test fun locNoteSaysWhenAndIfBeforeTheSos() {
        val z = java.time.ZoneId.of("Asia/Ho_Chi_Minh")
        val at = java.time.ZonedDateTime.of(2026, 11, 18, 14, 40, 0, 0, z).toInstant().toEpochMilli()
        assertEquals("Vị trí lúc 14:40", Logic.locNote(Logic.Loc(1.0, 2.0, at + 20_000), at, TestTr.VI, at + 60_000, z))
        assertEquals("Vị trí lúc 14:32 (trước lúc bấm SOS)", Logic.locNote(Logic.Loc(1.0, 2.0, at - 8 * 60_000), at, TestTr.VI, at + 60_000, z))
        assertEquals("Location at 17/11 09:05", Logic.locNote(Logic.Loc(1.0, 2.0, java.time.ZonedDateTime.of(2026, 11, 17, 9, 5, 0, 0, z).toInstant().toEpochMilli()), 0, TestTr.EN, at, z))
        assertEquals("", Logic.locNote(Logic.Loc(1.0, 2.0, 0), at, TestTr.VI, at, z))
    }

    @Test fun releasedQuietly() {
        val ev = listOf("released" to 1_000_000L)
        assertTrue(Logic.releasedQuietly(ev, 1_000_000L + 5_000, 1_000_000L + 600_000))
        assertFalse("still syncing", Logic.releasedQuietly(ev, 1_000_000L + 590_000, 1_000_000L + 600_000))
        assertFalse("too soon", Logic.releasedQuietly(ev, 1_000_000L, 1_000_000L + 60_000))
        assertFalse("release failed", Logic.releasedQuietly(ev + ("releaseFail" to 1_001_000L), 1_000_000L, 1_000_000L + 600_000))
        assertFalse("no event", Logic.releasedQuietly(emptyList(), 0, 1_000_000L))
    }

    // ---- kid notifications mirror ----
    private fun nr(id: Long, hit: Boolean = false) = Logic.NfRow(id, id / 1000, "Zalo", "Mẹ", "con về chưa", hit)

    @Test fun nfFirstLookOnlyRecords() {
        val p = Logic.nfPlan(listOf(nr(5_000_000), nr(6_000_000)), 0, 7_000, firstLook = true, more = true)
        assertTrue(p.show.isEmpty()); assertFalse(p.more); assertEquals(7_000_000L, p.cursor)
        assertEquals("no rows yet: the kid clock", 9_000_000L, Logic.nfPlan(emptyList(), 0, 9_000, firstLook = true).cursor)
    }

    @Test fun nfNewRowsOldestFirstWithoutKeywordRows() {
        val p = Logic.nfPlan(listOf(nr(7_000_000), nr(5_000_000), nr(6_000_000, hit = true), nr(4_000_000)), 4_000_000, 8_000, false)
        assertEquals(listOf(5_000_000L, 7_000_000L), p.show.map { it.id })
        assertEquals("past the keyword row too", 7_000_000L, p.cursor)
        assertEquals("nothing new: cursor stays", 7_000_000L, Logic.nfPlan(listOf(nr(6_000_000)), 7_000_000, 8_000, false).cursor)
    }

    @Test fun nfMoreOnlyWhenEveryRowIsNew() {
        assertTrue(Logic.nfPlan(listOf(nr(5_000_000), nr(6_000_000)), 4_000_000, 8_000, false, more = true).more)
        assertFalse("an old row is in the list: nothing was cut", Logic.nfPlan(listOf(nr(3_000_000), nr(6_000_000)), 4_000_000, 8_000, false, more = true).more)
    }

    @Test fun nfKidClockBackResets() {
        // cursor at kid time 100 000 s, the kid now says 50 000 s: start again, show nothing
        val p = Logic.nfPlan(listOf(nr(49_000_000_000)), 100_000_000_000, 50_000_000, false)
        assertTrue(p.show.isEmpty()); assertEquals(50_000_000_000L, p.cursor)
        assertEquals("within 60 s: normal", 1, Logic.nfPlan(listOf(nr(50_010_000_000)), 50_005_000_000, 49_990_000, false).show.size)
    }

    @Test fun nfMergeKeepsNewestLines() {
        val a = Logic.nfMerge(null, (1..4).map { "l$it" }, false)
        val b = Logic.nfMerge(a, (5..8).map { "l$it" }, true)
        assertEquals((3..8).map { "l$it" }, b.lines); assertEquals(2, b.extra); assertTrue(b.more)
        assertEquals(b, Logic.NfShown.fromJson(b.toJson()))
        assertNull(Logic.NfShown.fromJson(null))
        assertEquals("Zalo · Mẹ: con về chưa", Logic.nfLine(nr(1)))
        assertEquals("Zalo · hi", Logic.nfLine(Logic.NfRow(1, 0, "Zalo", "", "hi", false)))
    }

    @Test fun nfRowsFromJson() {
        val a = JSONArray("""[{"id":5000001,"t":5000,"pkg":"com.x","title":"A","text":"B","hit":"bad"},{"t":1},"x"]""")
        val r = Logic.nfRows(a)
        assertEquals(1, r.size); assertEquals("com.x", r[0].app); assertTrue(r[0].hit)
    }
}
