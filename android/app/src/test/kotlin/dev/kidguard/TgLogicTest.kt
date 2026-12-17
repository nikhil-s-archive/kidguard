package dev.kidguard

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TgLogicTest {
    private val now = 1_800_000_000_000L

    @Test fun parse() {
        assertEquals(TgLogic.Cmd("limit", listOf("90"), "90"), TgLogic.parse("/limit@KidBot 90"))
        assertEquals(TgLogic.Cmd("msg", listOf("về", "ăn", "cơm"), "về ăn cơm"), TgLogic.parse("/msg về ăn cơm"))
        assertEquals(TgLogic.Cmd("status", emptyList(), ""), TgLogic.parse(" /STATUS "))
        assertNull(TgLogic.parse("hello"))
        assertNull(TgLogic.parse("/"))
        assertNull(TgLogic.parse("/rm -rf"[0] + "a.b"))
    }

    @Test fun minutes() {
        assertEquals(30, TgLogic.minutes("30", 1, 600))
        assertEquals(30, TgLogic.minutes("30m", 1, 600))
        assertEquals(120, TgLogic.minutes("2h", 1, 600))
        assertEquals(90, TgLogic.minutes("1h30", 1, 600))
        assertEquals(0, TgLogic.minutes("0", 0, 600))
        assertNull(TgLogic.minutes("0", 1, 600))
        assertNull(TgLogic.minutes("abc", 1, 600))
        assertNull(TgLogic.minutes("", 1, 600))
        assertNull(TgLogic.minutes("999", 1, 600))
    }

    @Test fun token() {
        assertTrue(TgLogic.tokenOk("123456789:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw"))
        assertFalse(TgLogic.tokenOk("123456789:short"))
        assertFalse(TgLogic.tokenOk("abc:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw"))
    }

    @Test fun code() {
        assertTrue(TgLogic.codeOk(" 123456 ", "123456", now + 1, now))
        assertFalse(TgLogic.codeOk("123456", "123456", now, now))
        assertFalse(TgLogic.codeOk("123457", "123456", now + 1, now))
        assertFalse(TgLogic.codeOk("", "", now + 1, now))
    }

    @Test fun ruleEditsBumpRev() {
        val r = Rules(rev = now + 5, bonusDay = "2026-11-09", bonusMin = 20, dailyByDay = List(7) { 60 })
        val b = TgLogic.bonus(r, "2026-11-10", 30, now)
        assertEquals(30, b.bonusMin); assertEquals("2026-11-10", b.bonusDay); assertTrue(b.rev > r.rev)
        assertEquals(60, TgLogic.bonus(b, "2026-11-10", 30, now).bonusMin)
        assertEquals(List(7) { 90 }, TgLogic.limit(r, 90, now).dailyByDay)
        assertEquals(emptyList<Int>(), TgLogic.limit(Rules(), 90, now).dailyByDay)
        assertEquals(90, TgLogic.limit(Rules(), 90, now).dailyMin)
        assertEquals(now + 60 * 60_000L, TgLogic.pause(Rules(), 60, now).pausedUntil)
        assertEquals(0, TgLogic.resume(TgLogic.pause(Rules(), 60, now), now).pausedUntil)
        assertEquals(setOf("a.b"), TgLogic.block(Rules(), "a.b", true, now).blocked)
        assertEquals(emptySet<String>(), TgLogic.block(Rules(blocked = setOf("a.b")), "a.b", false, now).blocked)
    }

    private fun st() = JSONObject().put("usedMs", 65 * 60_000L).put("limitMin", 120).put("leftMs", 55 * 60_000L).put("battery", 80)
        .put("charging", true).put("screenOn", true).put("current", "YouTube")
        .put("net", JSONObject().put("type", "wifi").put("ssid", "Nha"))
        .put("rules", JSONObject().put("pausedUntil", 0))
        .put("requests", JSONArray().put(JSONObject()))
        .put("apps", JSONArray()
            .put(JSONObject().put("pkg", "y.t").put("label", "YouTube").put("ms", 3_900_000).put("blocked", JSONObject.NULL))
            .put(JSONObject().put("pkg", "p.h").put("label", "Phone").put("ms", 30_000).put("protected", true).put("blocked", JSONObject.NULL))
            .put(JSONObject().put("pkg", "g.m").put("label", "Game").put("ms", 120_000).put("blocked", "app")))

    @Test fun statusText() {
        val t = TgLogic.status(st(), "Bin", "vi", now) { "10:00" }
        assertTrue(t, t.contains("Bin") && t.contains("1 giờ 5 phút") && t.contains("còn 55 phút") && t.contains("80% ⚡") && t.contains("Wi-Fi Nha") && t.contains("1 lời xin"))
        val e = TgLogic.status(st(), "Bin", "en", now) { "10:00" }
        assertTrue(e, e.contains("1h 5m") && e.contains("55m left"))
    }

    @Test fun appsAndPicker() {
        val a = TgLogic.apps(st(), "en")
        assertTrue(a, a.contains("YouTube – 1h 5m") && a.contains("Game – 2m ⛔") && !a.contains("Phone"))
        assertEquals(listOf("y.t" to "YouTube", "g.m" to "Game"), TgLogic.pickApps(st(), emptySet(), false))
        assertEquals(listOf("y.t" to "YouTube"), TgLogic.pickApps(st(), setOf("g.m"), false))
        assertEquals(listOf("g.m" to "Game", "x.z" to "x.z"), TgLogic.pickApps(st(), setOf("x.z", "g.m"), true))
    }

    @Test fun keyboardAndSeen() {
        val k = TgLogic.keyboard(listOf(listOf("A" to "b:a", "B" to "b:" + "x".repeat(80))))
        assertEquals(64, k.getJSONArray("inline_keyboard").getJSONArray(0).getJSONObject(1).getString("callback_data").length)
        assertEquals(listOf("b", "c", "d"), TgLogic.remember(listOf("a", "b", "c"), listOf("c", "d"), 3))
    }

    @Test fun textsBothLanguages() {
        for (l in listOf("vi", "en")) {
            assertTrue(TgLogic.s(l, "help", "Bin").contains("/status"))
            assertEquals(if (l == "vi") "Đã cho thêm 30 phút hôm nay (tổng thêm 50 phút)." else "30 more minutes today (50 extra in total).", TgLogic.s(l, "bonusDone", 30, 50))
        }
        assertEquals("cần chế độ Device Owner", TgLogic.err("vi", "not owner"))
        assertEquals("weird", TgLogic.err("en", "weird"))
    }

    private fun datas(k: org.json.JSONObject) = k.getJSONArray("inline_keyboard").let { rows ->
        (0 until rows.length()).flatMap { i -> rows.getJSONArray(i).let { r -> (0 until r.length()).map { r.getJSONObject(it).getString("callback_data") } } } }

    @Test fun menuButtonsAllRun() {
        for (l in listOf("vi", "en")) {
            val all = datas(TgLogic.menu(l)) + listOf("bonus", "pause", "limit", "bed", "rec").flatMap { datas(TgLogic.sub(l, it)!!) } + datas(TgLogic.statusKb(l))
            for (d in all) when {
                d.startsWith("c:") -> assertTrue(d, TgLogic.fromData(d) != null)
                d.startsWith("n:") -> assertTrue(d, d == "n:main" || TgLogic.sub(l, d.removePrefix("n:")) != null)
                else -> assertEquals("r:status", d)
            }
            assertTrue(all.all { it.toByteArray().size <= 64 })
            val texts = TgLogic.menu(l).toString() + TgLogic.statusKb(l) + TgLogic.replyKb(l) + listOf("bonus", "pause", "limit", "bed", "rec").map { TgLogic.sub(l, it) }
            assertFalse(texts, Regex("\"(b|kbPh)\\.?[a-zA-Z]*\"").containsMatchIn(texts.replace("\"callback_data\"", "")) && texts.contains("\"b."))
            for (k in listOf("menu", "subBonus", "subPause", "subRec", "msgAsk", "botShort", "botDesc")) assertFalse(k, TgLogic.s(l, k, "x") == k)
        }
        assertEquals(TgLogic.Cmd("bonus", listOf("30"), "30"), TgLogic.fromData("c:bonus 30"))
        assertEquals(TgLogic.Cmd("limit", listOf("0"), "0"), TgLogic.fromData("c:limit 0"))
        assertNull(TgLogic.sub("vi", "nope"))
    }

    @Test fun replyKeyboard() {
        assertEquals("status", TgLogic.fromButton("📊 Tình hình")!!.name)
        assertEquals("menu", TgLogic.fromButton("📋 Menu")!!.name)
        assertEquals("locate", TgLogic.fromButton(" 📍 Location ")!!.name)
        assertNull(TgLogic.fromButton("hello"))
        assertTrue(TgLogic.replyKb("vi").getBoolean("is_persistent"))
    }

    @Test fun fmtDropsZero() {
        assertEquals("2 giờ", TgLogic.fmt(120 * 60_000L, "vi")); assertEquals("1h 30m", TgLogic.fmt(90 * 60_000L, "en"))
        assertEquals("15 phút", TgLogic.fmt(15 * 60_000L, "vi"))
    }

    @Test fun languages() {
        assertEquals("vi", TgLogic.langOf("vi-VN", "en")); assertEquals("en", TgLogic.langOf("fr", "vi"))
        assertEquals("vi", TgLogic.langOf("", "vi")); assertEquals("en", TgLogic.langOf(null, "en"))
        assertEquals("vi", TgLogic.langOf("vn", "en"))
        for (l in listOf("vi", "en")) for (k in listOf("busyOne", "newLink", "locOld", "e.upload", "e.gone", "e.no audio")) assertFalse(k, TgLogic.s(l, k, "x", 1) == k)
        assertTrue(TgLogic.s("en", "newLink", "Mom").contains("Mom"))
        val vi = datas(TgLogic.menu("vi")); val en = datas(TgLogic.menu("en"))
        assertTrue(vi.contains("c:lang en") && en.contains("c:lang vi"))
        assertEquals(TgLogic.Cmd("lang", listOf("en"), "en"), TgLogic.fromData("c:lang en"))
        assertTrue(TgLogic.s("vi", "help", "Bin").contains("/lang") && TgLogic.s("en", "help", "Bin").contains("/lang"))
        assertTrue(TgLogic.menu("en").toString().contains("Status") && TgLogic.menu("vi").toString().contains("Tình hình"))
    }

    @Test fun codeNowGivesCurrentCodeSecondsLeftAndNext() {
        val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"   // RFC 6238 SHA1 key "12345678901234567890"
        val (c, left, next) = TgLogic.codeNow(secret, 59_000)!!
        assertEquals("287082", c)                         // RFC vector 94287082 at T=59 s, last 6 digits
        assertEquals(1, left)
        assertEquals(Totp.code(Totp.decode(secret)!!, 2), next)
        assertNull(TgLogic.codeNow("", 59_000))
        assertFalse(TgLogic.isAction("code"))
        assertFalse(TgLogic.isAction("digest"))   // a /digest typed before an offline hour is still answered
    }

    private fun req(id: String = "ab12", kind: String = "time", min: Int = 30) = JSONObject().put("id", id).put("at", now).put("kind", kind).put("min", min).put("pkg", "com.x").put("app", "Game")

    @Test fun requestButtonsHalfSameDouble() {
        assertEquals(listOf(15, 30, 60), TgLogic.reqOpts(30))
        assertEquals(listOf(5, 15, 30), TgLogic.reqOpts(15))
        assertEquals(listOf(15, 30, 60), TgLogic.reqOpts(0))
        assertEquals(listOf(300, 600), TgLogic.reqOpts(600).filter { it >= 300 })
        val d = datas(TgLogic.reqKb("vi", req()))
        assertEquals(listOf("ry:ab12:15", "ry:ab12:30", "ry:ab12:60", "rn:ab12"), d)
        assertEquals(listOf("ra:ab12", "rb:ab12"), datas(TgLogic.reqKb("en", req(kind = "app"))))
        assertTrue(TgLogic.reqText("vi", "An", req(kind = "app")).contains("Game"))
        // a remind is a new alert key, the first one keeps the plain key
        assertEquals("r:ab12", TgLogic.reqKey(req()))
        assertEquals("r:ab12@${now + 1000}", TgLogic.reqKey(req().put("remindAt", now + 1000)))
    }

    @Test fun staleTapsAfterGap() {
        assertEquals(0, TgLogic.gapMin(0, now))
        assertEquals(0, TgLogic.gapMin(now - 60_000, now))
        assertEquals(25, TgLogic.gapMin(now - 25 * 60_000, now))
        assertTrue(TgLogic.isActionData("ry:ab12:30")); assertTrue(TgLogic.isActionData("c:lock")); assertTrue(TgLogic.isActionData("k:1"))
        assertFalse(TgLogic.isActionData("n:main")); assertFalse(TgLogic.isActionData("r:status")); assertFalse(TgLogic.isActionData("c:status")); assertFalse(TgLogic.isActionData("f:1"))
        assertTrue(TgLogic.s("vi", "gapOld", 25).contains("25"))
    }

    @Test fun giveUsesGrant() {
        val r = Rules()
        val (daily, pass1) = TgLogic.give(r, "", 30, now, "2027-01-15")
        assertFalse(pass1); assertEquals(30, daily.bonusMin); assertTrue(daily.rev > r.rev)
        val (bed, pass2) = TgLogic.give(r, "bedtime", 30, now, "2027-01-15")
        assertTrue(pass2); assertEquals(now + 30 * 60_000L, bed.passUntil); assertEquals(0, bed.bonusMin)
    }

    @Test fun approveAndLimitAndLost() {
        val r = Rules(blocked = setOf("a"), approved = setOf("b"))
        assertEquals(setOf("a2") + "a", TgLogic.approve(r, "a2", false, now).blocked)
        TgLogic.approve(r, "a", true, now).let { assertTrue("a" in it.approved); assertFalse("a" in it.blocked) }
        val w = Rules(dailyByDay = listOf(60, 60, 90, 90, 90, 120, 120))
        assertTrue(TgLogic.limitDiffers(w)); assertFalse(TgLogic.limitDiffers(Rules(dailyByDay = List(7) { 60 }))); assertFalse(TgLogic.limitDiffers(Rules(dailyMin = 60)))
        assertEquals(listOf(60, 60, 45, 90, 90, 120, 120), TgLogic.limitToday(w, 45, 3, now).dailyByDay)
        assertEquals(List(7) { 45 }, TgLogic.limit(w, 45, now).dailyByDay)
        assertEquals("all" to "120", TgLogic.limitArgs(listOf("all", "120"))); assertEquals("today" to "90", TgLogic.limitArgs(listOf("today", "90"))); assertEquals("" to "90", TgLogic.limitArgs(listOf("90")))
        assertEquals(setOf("c:limit all 90", "c:limit today 90", "n:main"), datas(TgLogic.limitAskKb("vi", 90)).toSet())
        val l = TgLogic.lost(Rules(), true, "x".repeat(300), now); assertTrue(l.lostOn); assertEquals(200, l.lostMsg.length)
        assertEquals("Call 0912", TgLogic.lostMsgOf(TgLogic.parse("/lost on Call 0912")!!)); assertEquals("hi", TgLogic.lostMsgOf(TgLogic.parse("/lost hi")!!))
        assertNull(TgLogic.lostMsgOf(TgLogic.parse("/lost")!!)); assertNull(TgLogic.lostMsgOf(TgLogic.parse("/lost off")!!)); assertNull(TgLogic.lostMsgOf(TgLogic.parse("/lost go")!!))
    }

    @Test fun alertLevels() {
        for (imp in listOf("sos", "important", "info")) assertTrue(TgLogic.quietOk("all", imp))
        assertTrue(TgLogic.quietOk("important", "important")); assertFalse(TgLogic.quietOk("important", "info")); assertTrue(TgLogic.quietOk("important", "sos"))
        assertFalse(TgLogic.quietOk("sos", "important")); assertFalse(TgLogic.quietOk("sos", "info")); assertTrue(TgLogic.quietOk("sos", "sos"))
        assertEquals("sos", TgLogic.importance("sos", true)); assertEquals("important", TgLogic.importance("tamper", true)); assertEquals("info", TgLogic.importance("battery", false))
        assertTrue(datas(TgLogic.quietKb("vi", "sos")).contains("c:quiet important"))
    }

    @Test fun undoOnlyWhatChanged() {
        val before = Rules(bonusDay = "d", bonusMin = 10, pausedUntil = 5)
        val after = before.copy(bonusMin = 40)
        val cur = after.copy(pausedUntil = 999)   // a later edit of something else stays
        val u = TgLogic.undo(cur, before, after, now)
        assertEquals(10, u.bonusMin); assertEquals(999, u.pausedUntil); assertTrue(u.rev >= cur.rev)
    }

    @Test fun answeredAndNowAndStatus() {
        val hm = { _: Long -> "20:14" }
        assertEquals("✅ Bố đã cho 15 phút lúc 20:14", TgLogic.answered("vi", "Bố", true, "time", 15, "", now, hm))
        assertEquals("❎ Mom said no at 20:14", TgLogic.answered("en", "Mom", false, "time", 0, "", now, hm))
        assertTrue(TgLogic.answered("vi", "Bố", true, "app", 0, "Game", now, hm).contains("Game"))
        val st = JSONObject().put("now", JSONObject().put("why", "bedtime").put("until", now + 1000))
        assertTrue(TgLogic.status(st, "An", "vi", now, hm).contains("giờ ngủ (tới 20:14)"))
        assertEquals("", TgLogic.nowLine(JSONObject().put("now", JSONObject().put("why", "")), "en", hm))
        assertEquals("com.a", TgLogic.newAppPkg(JSONObject().put("apps", JSONArray().put(JSONObject().put("pkg", "com.a").put("label", "Game").put("new", true)).put(JSONObject().put("pkg", "com.b").put("label", "Game").put("new", false))), "Installed Game"))
        for (l in listOf("vi", "en")) for (k in TgLogic.menu(l).toString().let { listOf("b.requests", "b.quiet", "b.lost", "aReqApp", "lostAsk", "limitAsk", "groupHint", "passDone", "undone", "ansSos", "ansGone", "sosGot")}) assertFalse(k, TgLogic.s(l, k) == k)
        assertTrue(datas(TgLogic.menu("vi")).containsAll(listOf("c:requests", "c:quiet", "c:lost")))
        assertEquals("Vị trí lúc 20:14 (sai số ~30 m)", TgLogic.pinLabel("vi", JSONObject().put("t", now).put("acc", 30.0), now, hm))
    }

    @Test fun splitLongText() {
        assertEquals(listOf("short"), TgLogic.split("short"))
        assertEquals(listOf(""), TgLogic.split(""))
        val lines = (1..300).joinToString("\n") { "line $it " + "x".repeat(30) }
        val parts = TgLogic.split(lines)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.isNotEmpty() && it.length <= TgLogic.MSG_MAX })
        assertEquals(lines, parts.joinToString("\n"))                       // cut only at line ends, nothing lost
        val one = "y".repeat(9000)                                          // one over-long line: cut hard
        assertEquals(listOf(4000, 4000, 1000), TgLogic.split(one).map { it.length })
        assertEquals(listOf("ab", "cd", "e"), TgLogic.split("ab\ncd\ne", 2))
        assertEquals(listOf("a\nb", "c"), TgLogic.split("a\nb\nc", 3))
    }

    @Test fun digest() {
        assertTrue(TgLogic.digestable("e:1", "zoneIn", false))
        assertFalse(TgLogic.digestable("e:1", "tamper", false))             // has its own buttons
        assertFalse(TgLogic.digestable("e:1", "newApp", false))
        assertFalse(TgLogic.digestable("e:1", "pinFail", true))             // comes with a photo
        assertFalse(TgLogic.digestable("s:1", "", false))                   // SOS: always its own message
        val d = TgLogic.digest("en", "Bi", listOf(200L to "second", 100L to "first"), { "t$it" })
        assertEquals("🔔 Bi: 2 new alerts\n• t100 first\n• t200 second", d)
        assertTrue(TgLogic.digest("vi", "Bi", listOf(1L to "a"), { "" }).startsWith("🔔 Bi: 1 thông báo mới"))
    }

    @Test fun pollWait() {
        assertEquals(7_000L, TgLogic.pollWaitMs(429, 7, 0))                 // as long as Telegram says
        assertEquals(300_000L, TgLogic.pollWaitMs(429, 99_999, 3))
        assertEquals(1_000L, TgLogic.pollWaitMs(429, 0, 0))
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), (0..5).map { TgLogic.pollWaitMs(502, 5, it) })
    }

    @Test fun strangerChatBlockExpires() {
        val m = HashMap<Long, Pair<Int, Long>>()
        for (i in 1..2) { assertTrue(TgLogic.chatMayTry(m, 7, now)); TgLogic.chatMiss(m, 7, now) }
        assertTrue(TgLogic.chatMayTry(m, 7, now))            // 3rd try still allowed
        TgLogic.chatMiss(m, 7, now)                          // 3rd miss starts the block
        assertFalse(TgLogic.chatMayTry(m, 7, now + 1))
        assertFalse(TgLogic.chatMayTry(m, 7, now + TgLogic.CHAT_BLOCK_MS - 1))
        assertTrue(TgLogic.chatMayTry(m, 8, now))            // other chats unaffected
        assertTrue(TgLogic.chatMayTry(m, 7, now + TgLogic.CHAT_BLOCK_MS))   // 15 min later: fresh tries
        TgLogic.chatMiss(m, 7, now + TgLogic.CHAT_BLOCK_MS)
        assertTrue(TgLogic.chatMayTry(m, 7, now + TgLogic.CHAT_BLOCK_MS))   // counter restarted at 1
    }

    @Test fun commandAgeSplit() {
        val dateSec = now / 1000 - 30 * 60       // 30 min old
        assertTrue(TgLogic.tooOld(dateSec, now, "lock")); assertTrue(TgLogic.tooOld(dateSec, now, "ring"))
        assertTrue(TgLogic.tooOld(dateSec, now, "wake")); assertTrue(TgLogic.tooOld(dateSec, now, "pinreset"))
        assertTrue(TgLogic.tooOld(dateSec, now, "unlink"))
        assertFalse(TgLogic.tooOld(dateSec, now, "limit")); assertFalse(TgLogic.tooOld(dateSec, now, "bonus"))
        assertTrue(TgLogic.tooOld(now / 1000 - 61 * 60, now, "limit"))
        assertFalse(TgLogic.tooOld(now / 1000 - 5 * 60, now, "lock"))
        assertFalse(TgLogic.tooOld(0, now, "lock"))
    }

    @Test fun notifBatch() {
        val hm = { t: Long -> "%02d:%02d".format(t / 60, t % 60) }
        val rows = (1..20).map { NotifFeedRow(it.toLong(), 600L + it, "Zalo", "Mẹ", "con ăn cơm\nchưa $it", if (it == 20) "cơm" else null) }
        val m = TgLogic.notifBatch("vi", "Bin", rows, hm)
        val lines = m.lines()
        assertEquals("🔔 Bin: 20 thông báo", lines[0])
        assertEquals(21, lines.size)   // every row (send() splits a long text), newlines in a text flattened
        assertEquals("• 10:20 🔑 Zalo · Mẹ: con ăn cơm chưa 20", lines.last())
        // title equal to the text is not repeated; empty body = app only
        val one = TgLogic.notifBatch("en", "Bin", listOf(NotifFeedRow(1, 0, "Gmail", "Hi", "Hi", null), NotifFeedRow(2, 0, "Clock", "", "", null)), hm)
        assertEquals(listOf("🔔 Bin: 2 notifications", "• 00:00 Gmail · Hi", "• 00:00 Clock"), one.lines())
        assertTrue(TgLogic.s("vi", "help", "Bin").contains("/notif"))
        assertFalse(TgLogic.isAction("notif"))
    }

    @Test fun evPlan() {
        val now = 100_000_000L
        fun ev(kind: String, t: Long, shot: Boolean = false) = JSONObject().put("id", kind).put("t", t).put("kind", kind).apply { if (shot) put("shot", "x") }
        // log-only and day-old rows are passed over, a fresh wrong-PIN event without its photo holds the rest
        val (todo, upTo) = TgLogic.evPlan(listOf(3L to ev("tsDown", now), 5L to ev("old", now - 25 * 3600_000L), 6L to ev("zoneIn", now),
            9L to ev("tamper", now - 2_000), 12L to ev("battery", now)), now)
        assertEquals(listOf(6L), todo.map { it.first })
        assertEquals(6L, upTo)
        // with its photo, or after 10 s, it goes
        assertEquals(listOf(9L, 12L), TgLogic.evPlan(listOf(9L to ev("tamper", now - 2_000, shot = true), 12L to ev("battery", now)), now).first.map { it.first })
        assertEquals(12L, TgLogic.evPlan(listOf(9L to ev("tamper", now - 11_000), 12L to ev("battery", now)), now).second)
        assertEquals(emptyList<Long>() to 0L, TgLogic.evPlan(emptyList(), now).let { it.first.map { p -> p.first } to it.second })
    }

    @Test fun snapClipArgs() {
        assertFalse(TgLogic.camBack(emptyList()))
        assertTrue(TgLogic.camBack(listOf("back")))
        assertTrue(TgLogic.camBack(listOf("SAU")))
        assertFalse(TgLogic.camBack(listOf("front")))
        assertEquals(15 to false, TgLogic.clipArgs(emptyList()))
        assertEquals(30 to true, TgLogic.clipArgs(listOf("back", "30")))
        assertEquals(20 to false, TgLogic.clipArgs(listOf("20s", "front")))
        assertEquals(5 to false, TgLogic.clipArgs(listOf("1")))
        assertEquals(30 to false, TgLogic.clipArgs(listOf("600")))
        assertEquals(15 to true, TgLogic.clipArgs(TgLogic.parse("/clip back")!!.args))
        assertEquals(864 to 480, TgLogic.clipSize(listOf(1920 to 1080, 1280 to 720, 864 to 480, 640 to 480, 320 to 240)))
        assertEquals(640 to 480, TgLogic.clipSize(listOf(1920 to 1080, 640 to 480, 176 to 144)))
        assertEquals(1280 to 720, TgLogic.clipSize(listOf(1920 to 1080, 1280 to 720)))
        assertNull(TgLogic.clipSize(emptyList()))
        assertTrue(TgLogic.isUrgent("snap") && TgLogic.isUrgent("clip") && TgLogic.isAction("clip"))
        assertTrue(TgLogic.s("vi", "help", "X").contains("/clip") && TgLogic.s("en", "help", "X").contains("/snap"))
    }

    @Test fun watchOnTapTurnsOnlyThatRuleOn() {
        val r = Rules()
        val c = TgLogic.watchOn(r, "cam", now)
        assertTrue(c.watch.cam); assertFalse(c.watch.notif.on); assertTrue(c.rev > r.rev)
        val n = TgLogic.watchOn(r, "notif", now)
        assertTrue(n.watch.notif.on); assertFalse(n.watch.cam)
        assertEquals(r.copy(rev = 0), TgLogic.watchOn(r, "x", now).copy(rev = 0))
        assertEquals("cam", TgLogic.watchOf("snap")); assertEquals("cam", TgLogic.watchOf("clip")); assertEquals("notif", TgLogic.watchOf("notif"))
    }

    @Test fun watchDataKeepsOriginalArgs() {
        val c = TgLogic.parse("/clip 30 back")!!
        val d = TgLogic.watchData(c)
        assertEquals("w:clip 30 back", d); assertTrue(d.length <= 64)
        assertEquals(c.args, TgLogic.fromWatchData(d)!!.args)
        assertEquals("snap", TgLogic.fromWatchData("w:snap")!!.name)
        assertNull(TgLogic.fromWatchData("w:rec")); assertNull(TgLogic.fromWatchData("c:snap"))
        assertTrue(TgLogic.isActionData(d))
        for (k in listOf("camAsk", "camNow", "notifAsk", "b.camSnap", "b.camClip", "b.notifOn")) assertNotEquals(TgLogic.s("vi", k), TgLogic.s("en", k))
    }
    // ---- 0.9.91: /report, /mode, alert texts ----
    private fun day(d: String, ms: Long, apps: Map<String, Long> = emptyMap(), unl: Int = -1, first: Int = -1, last: Int = -1, blk: Int = 0, req: Int = 0) =
        JSONObject().put("d", d).put("ms", ms).put("apps", JSONObject(apps)).put("unl", if (unl < 0) JSONObject.NULL else unl)
            .put("first", if (first < 0) JSONObject.NULL else first).put("last", if (last < 0) JSONObject.NULL else last).put("blk", blk).put("req", req)

    @Test fun weekStartsAreMondays() {
        assertEquals("2026-12-07" to "2026-11-30", TgLogic.weekStarts("2026-12-09"))   // Wednesday
        assertEquals("2026-12-07" to "2026-11-30", TgLogic.weekStarts("2026-12-07"))   // Monday
        assertEquals("2026-12-07" to "2026-11-30", TgLogic.weekStarts("2026-12-13"))   // Sunday
    }

    @Test fun reportThisWeekVsLast() {
        val h = 3_600_000L
        val days = JSONArray().put(day("2026-11-30", 2 * h)).put(day("2026-12-01", 2 * h))   // last week: avg 2h
            .put(day("2026-12-07", 3 * h, mapOf("yt" to 2 * h, "fb" to h), unl = 40, first = 400, last = 1300, blk = 2, req = 1))
            .put(day("2026-12-08", 3 * h, mapOf("yt" to h, "zl" to 30 * 60_000L), unl = 60, first = 480, last = 1380, blk = 1, req = 0))
        val td = JSONObject().put("2026-12-07", JSONObject().put("km", 4.5).put("mv", 3_600_000L)).put("2026-12-08", JSONObject().put("km", 1.0).put("mv", 600_000L)).put("2026-11-30", JSONObject().put("km", 99.0).put("mv", 1L))
        val vi = TgLogic.report(days, td, "2026-12-08", { if (it == "yt") "YouTube" else it }, "Bé", "vi")
        assertTrue(vi, vi.contains("6h00") && vi.contains("TB 3h00/ngày"))
        assertTrue(vi, vi.contains("▲ +50%") && vi.contains("TB 2h00"))
        assertTrue(vi, vi.contains("T2 3h00 · T3 3h00"))
        assertTrue(vi, vi.contains("1) YouTube 3h00") && vi.contains("2) fb 1h00") && vi.contains("3) zl 30m"))
        assertTrue(vi, vi.contains("TB 50 lần/ngày"))
        assertTrue(vi, vi.contains("06:40") && vi.contains("23:00"))
        assertTrue(vi, vi.contains("5.5 km") && vi.contains("1h10"))   // last week's 99 km is not counted
        assertTrue(vi, vi.contains("Chặn 3 lần") && vi.contains("xin thêm 1 lần"))
        val en = TgLogic.report(days, td, "2026-12-08", { it }, "Kid", "en")
        assertTrue(en, en.contains("Mon 3h00 · Tue 3h00") && en.contains("vs last week") && en.contains("3 blocks"))
        assertEquals(TgLogic.s("vi", "rpNone"), TgLogic.report(JSONArray(), JSONObject(), "2026-12-08", { it }, "Bé", "vi").lines().last())
        assertFalse(TgLogic.isAction("report"))
    }

    @Test fun modeSetOffAndLines() {
        val hm = { t: Long -> "H" + (t / 1000 % 100) }; val dm = { t: Long -> if (t < now + 86_400_000L) "7/12" else "9/12" }
        val r0 = Rules()
        val until = TgLogic.modeUntil(now, false).let { if (it <= now + 60_000L) TgLogic.modeUntil(now, true) else it }
        val r1 = TgLogic.modeSet(r0, "vi", "sick", until, now)!!
        assertEquals("Ngày ốm", r1.mode!!.name); assertEquals(until, r1.mode!!.until)
        assertEquals(240, r1.mode!!.over.optInt("dailyMin")); assertTrue(r1.rev > r0.rev)
        assertTrue(r1.effective(now).dailyMin == 240)
        assertEquals(0, r1.dailyMin)   // the base rules stay as they were
        assertNull(TgLogic.modeSet(r0, "vi", "nope", until, now)); assertNull(TgLogic.modeSet(r0, "vi", "sick", now, now))
        assertEquals(90, TgLogic.modeSet(r0, "en", "school", until, now)!!.mode!!.over.optInt("dailyMin"))
        assertEquals("Class time", TgLogic.modeSet(r0, "en", "school", until, now)!!.mode!!.over.getJSONArray("schedules").getJSONObject(0).optString("name"))
        assertNull(TgLogic.modeOff(r1, now + 1).mode)
        assertNull(TgLogic.undo(r1, r0, r1, now + 1).mode)   // undo of the apply
        assertTrue(TgLogic.modeLine(r1.mode, "vi", now, hm, dm)!!.startsWith("🎯 Đang: Ngày ốm tới "))
        val plan = Mode("Nghỉ hè", now + 90 * 86_400_000L, JSONObject(), now + 20 * 86_400_000L)
        assertTrue(TgLogic.modeLine(plan, "vi", now, hm, dm)!!.startsWith("🎯 Đã hẹn: Nghỉ hè 9/12–9/12"))
        assertNull(TgLogic.modeLine(null, "vi", now, hm, dm)); assertNull(TgLogic.modeLine(Mode("x", now - 1, JSONObject()), "vi", now, hm, dm))
        val kb = TgLogic.modeKb("vi", now, true).toString()
        assertTrue(kb.contains("c:mode off") && kb.contains("c:mode sick 1") && kb.contains("c:mode trip 1"))
        assertFalse(TgLogic.modeKb("vi", now, false).toString().contains("c:mode off"))
        assertTrue(TgLogic.statusExtra(r1.mode, 12, 3.25, 5_400_000L, "vi", now, hm, dm).let { it.contains("Mở máy hôm nay: 12") && it.contains("3.3 km") && it.contains("1h30") && it.contains("🎯") })
        assertEquals("", TgLogic.statusExtra(null, 0, 0.0, 0L, "vi", now, hm, dm))
    }

    @Test fun appAlerts() {
        val un = JSONObject().put("kind", "unusual").put("pkg", "com.yt").put("ms", 3 * 3_600_000L).put("avg", 20 * 60_000L)
        assertEquals("📈 Bé: YouTube hôm nay dùng 3h00, thường 20m", TgLogic.alertText("vi", un, "Bé", "YouTube"))
        assertTrue(TgLogic.alertText("en", un.put("avg", 0L), "Kid", "YouTube")!!.contains("new, barely used"))
        assertTrue(TgLogic.alertText("vi", JSONObject().put("kind", "watchOpen"), "Bé", "Roblox")!!.contains("Roblox"))
        val sp = TgLogic.alertText("en", JSONObject().put("kind", "speed").put("kmh", 70).put("lat", 10.77).put("lng", 106.7), "Kid", "?")!!
        assertTrue(sp, sp.contains("70 km/h") && sp.endsWith("https://maps.google.com/?q=10.77,106.7"))
        assertNull(TgLogic.alertText("vi", JSONObject().put("kind", "zoneIn"), "Bé", "x"))
        assertEquals("com.yt", TgLogic.appAlertPkg(un)); assertNull(TgLogic.appAlertPkg(JSONObject().put("pkg", "a".repeat(70))))
        assertTrue(TgLogic.appAlertKb("vi", "com.yt").toString().let { it.contains("an:com.yt") && it.contains("\"ig\"") })
        assertFalse(TgLogic.isActionData("ig"))
        for (k in listOf("unusual", "watchOpen", "speed")) assertFalse(TgLogic.digestable("e:1", k, false))
        for (k in listOf("aUnusual", "aWatch", "aSpeed", "b.blockApp", "b.ignore", "b.report", "b.mode", "modeNow", "rpUse", "rpWd", "stKm")) assertNotEquals(TgLogic.s("vi", k), TgLogic.s("en", k))
    }

    @org.junit.Test fun speedAlertRingsAndPassesQuietImportant() {
        val imp = TgLogic.importance("speed", Events.important("speed"))
        assertEquals("important", imp)
        assertEquals(true, TgLogic.quietOk("important", imp))
        assertEquals("info", TgLogic.importance("unusual", Events.important("unusual")))
        assertFalse(TgLogic.quietOk("important", TgLogic.importance("watchOpen", Events.important("watchOpen"))))
        assertNotEquals(TgLogic.s("vi", "modeSwap"), TgLogic.s("en", "modeSwap"))
    }
}
