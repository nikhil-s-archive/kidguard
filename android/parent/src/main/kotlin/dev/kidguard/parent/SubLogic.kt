package dev.kidguard.parent

import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Pure subscription / 30-minute trial rules for the `sub` flavor (`kidguard-parents-sub.apk`). Unit-tested in SubTest. */
object SubLogic {
    const val MIN_MS = 60L * 1000L
    const val HOUR_MS = 60L * MIN_MS
    const val DAY_MS = 24L * HOUR_MS
    const val TRIAL_MIN = 30
    const val TRIAL_MS = TRIAL_MIN * MIN_MS
    const val REPO = "nikhil-s-archive/kidguard"
    const val BRANCH = "subscriptions"
    /** Optional UPI payee address for one-tap plan payment (leave blank to use the pre-filled share flow). */
    const val UPI_ID = ""
    const val UPI_PAYEE = "puzzels Pro"
    private const val MIN_VALID_SERVER_MS = 1_672_531_200_000L   // 2023-01-01 UTC
    private const val COUPON_SALT = "kgsub:"
    /** Salted SHA-256 hashes of reusable phone-bound session master keys (primary + backup).
     *  Any hash can be revoked anytime via `masters/revoked` on branch `subscriptions` (one hash or `all` per line). */
    val MASTER_KEY_HASHES: Set<String> = setOf(
        "65555e631a41f9b68248bc44f77fa4bd1c5f2e8fdf4e703e3961bed7d3c494ba", // primary
        "1f0153eef4748e88c64cf6b7995ea8768bdcb7553993da2db56d0ef11881f58a", // backup
    )
    private val ACCOUNT_RE = Regex("^[a-z0-9][a-z0-9._@-]{2,63}$")
    private val COUPON_RE = Regex("^[A-Z0-9-]{4,32}$")
    private val REVOKED = setOf("revoked", "inactive", "false", "0", "off", "disabled")
    private val AUTH_PATH_RE = Regex("^/auth/(register|login|logout|kids|password|sub)$")
    private val CMD_PATH_RE = Regex("^/(api|c/[^/]+)/cmd$")
    private val CALL_PATH_RE = Regex("^/(api|c/[^/]+)/call$")
    private val CMD_TYPE_RE = Regex(""""type"\s*:\s*"([^"]+)"""")
    private val CALL_KIND_RE = Regex(""""kind"\s*:\s*"([^"]+)"""")
    private val BLOCKED_GET_PATHS = Regex("^/(api/(screen|mjpeg|screen-audio|call|notifs|snap|snaps|cam|apps)|c/[^/]+/(frame|live|call|notifs|snap|snaps|cam|apps))$")
    /** Long LAN names (`Guard.kt`) and short relay codes (`Wire.kt`) belonging to the 6 premium features. */
    private val PREMIUM_CMD_TYPES = setOf(
        "locate", "lc",                                   // Location
        "snap", "sn", "snapList", "sl", "snapUp", "su", "snapDel", "sd",   // Take photo & photo history
        "notifPull", "np",                                // Notification history
        "appRemove", "ar", "appGet", "ag", "apkInstall", "ax", "appOn", "ao",
        "clearData", "cl", "clearCache", "ca", "bgLimit", "bl", "bgRestore", "br", "rescan", "re",   // Apps
    )
    private val DATE_RE = Regex("""(?:^|[\s,;])(?:until\s*=\s*)?(\d{4}-\d{2}-\d{2})(?:T(\d{2}:\d{2}(?::\d{2})?Z))?(?=$|[\s,;])""", RegexOption.IGNORE_CASE)
    private val DAYS_RE = Regex("""(?:^|[\s,;])(?:days\s*=\s*(\d{1,5})|(\d{1,5})\s*d(?:ays?)?)(?=$|[\s,;])""", RegexOption.IGNORE_CASE)
    private val PLAIN_DAYS_RE = Regex("""^\d{1,5}$""")
    private val LIFETIME_RE = Regex("""(?:^|[\s,;])(lifetime|forever|permanent|unlimited)(?=$|[\s,;])""", RegexOption.IGNORE_CASE)

    /** Subscription plans shown in the Go Premium dialog. */
    data class Plan(val id: String, val price: String, val days: Int)
    val PLANS: List<Plan> = listOf(
        Plan("yearly", "₹2,500", 365),
        Plan("monthly", "₹300", 30),
        Plan("daily", "₹50", 1),
    )

    /**
     * Built-in coupon codes stored as salted SHA-256 hashes (`sha256("kgsub:" + normalizedCode) -> days`).
     * Remote coupons can also be added anytime on branch `subscriptions` at `coupons/<CODE>`.
     */
    val COUPON_HASHES: Map<String, Int> = mapOf(
        // Yearly (365 days - ₹2,500)
        "f6244ff2a934a2b6da0c24fc516e4fb65c5315ff0d306edfdeb3c1a18b467f9a" to 365,
        "6dfe4eebd986ebc97a4ea970ea3fc36c295aba3f23efde81e74ec1a7366d7b6c" to 365,
        "5d18e26c36918967fec6c6d9701efe27e80b64fa5c2b1038faa47556d21cee91" to 365,
        "d7e77a0636edc67f4e036adb5753fd406c99d62fd86bcb2192ba34c9ef497e48" to 365,
        "6f5eaa9662fea2649ecd2c9af045c7e4671e48617c6db79518937d32ad323e2c" to 365,
        // Monthly (30 days - ₹300)
        "1ea8250e69f51c0684309804a194cebabb06360d4110f25a60a05314b1865e2a" to 30,
        "c600580579034b598227421d2164d56f55a5c2c34e2550ea5b62e8d151682039" to 30,
        "eca6302dad34f31227da2b60a19fe183da2ea7b507bc2d753595213a678a49ee" to 30,
        "1df70989fcfc49f292d338969b91206f69bc9d1a4ffc25e6621c321acbea5899" to 30,
        "0e6ec09cc72e93c0e4081dd72cff5aa6e469f60addf68d705e7c0e458e2c9b20" to 30,
        // Daily (1 day - ₹50)
        "2991f86db73a146973be82f9ba9013be04bac3fe6e1b19b37613aacc9445351a" to 1,
        "6c3904ec81f7ead75f78497e317cb11042c120e627594961646163664df1789e" to 1,
        "14dbf338ade527a3894f634e0f21b96cb89189bfa7cff122890a4211c8fd81ef" to 1,
        "03bb765a6231911022397abf53dcb90ab9bca9a8b248fa09a5c84286565ad92f" to 1,
        "24df0abd6db36e3a6c724c5ffa83e4ee11755ba9da5c16694f0a10925b3feae6" to 1,
    )

    fun normalizeCoupon(raw: String?): String = raw?.trim()?.uppercase()?.replace(" ", "")?.takeIf { COUPON_RE.matches(it) } ?: ""

    fun couponHash(raw: String): String {
        val c = normalizeCoupon(raw)
        if (c.isEmpty()) return ""
        return MessageDigest.getInstance("SHA-256").digest((COUPON_SALT + c).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** Remote revocation file URL for master keys on branch `subscriptions`. */
    fun revokedMasterUrl(cacheBust: Long = 0L): String {
        val base = "https://raw.githubusercontent.com/$REPO/$BRANCH/masters/revoked"
        return if (cacheBust > 0L) "$base?t=$cacheBust" else base
    }

    /** Parses `masters/revoked` body (one 64-hex hash or `all` per line, ignoring blank lines and `#` comments). */
    fun parseRevokedHashes(body: String?): Set<String> =
        body.orEmpty().lineSequence()
            .map { it.substringBefore("#").trim().lowercase() }
            .filter { it == "all" || (it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' }) }
            .toSet()

    /** True when [raw] matches a non-revoked salted SHA-256 master key hash (constant-time check). */
    fun isMasterKey(raw: String?, revoked: Set<String> = emptySet()): Boolean {
        if ("all" in revoked) return false
        val h = couponHash(raw.orEmpty())
        if (h.isEmpty() || h in revoked) return false
        val hb = h.toByteArray(Charsets.US_ASCII)
        return MASTER_KEY_HASHES.any { MessageDigest.isEqual(hb, it.toByteArray(Charsets.US_ASCII)) }
    }

    /** True when an in-memory master-key unlock belongs to this phone (independent of signed-in account). */
    fun isSessionUnlocked(sessionDeviceId: String?, currentDeviceId: String): Boolean {
        return !sessionDeviceId.isNullOrEmpty() && currentDeviceId.isNotEmpty() && sessionDeviceId == currentDeviceId
    }

    /** Returns duration in days for a valid built-in coupon, or null if not in the local table. */
    fun couponDays(raw: String?): Int? {
        val h = couponHash(raw.orEmpty())
        return if (h.isEmpty()) null else COUPON_HASHES[h]
    }

    /** Optional remote coupon file URL on branch `subscriptions`. */
    fun couponUrl(raw: String?, cacheBust: Long = 0L): String? {
        val c = normalizeCoupon(raw)
        if (c.isEmpty()) return null
        val base = "https://raw.githubusercontent.com/$REPO/$BRANCH/coupons/$c"
        return if (cacheBust > 0L) "$base?t=$cacheBust" else base
    }

    /**
     * Parsed `accounts/<USERNAME>` file from the `subscriptions` branch:
     * - [active] = false if explicitly revoked (`revoked`, `inactive`, `false`, `0`, `off`, `disabled`).
     * - [untilMs] = UTC epoch ms when subscription expires (`0L` = lifetime / no expiry).
     * - [days] = duration in days when specified as a relative duration (`30d`, `days=30`, `30`).
     * - [sig] = normalized body text (prevents re-activating an already-expired relative duration without updating the file).
     */
    data class Grant(val active: Boolean, val untilMs: Long = 0L, val days: Int = 0, val sig: String = "") {
        val isLifetime: Boolean get() = active && untilMs == 0L
    }

    /** Lowercases, trims, and validates a parent account username (matches relay AUTH_USER); returns "" if invalid. */
    fun cleanAccount(raw: String?): String = raw?.trim()?.lowercase()?.takeIf { ACCOUNT_RE.matches(it) && !it.contains("..") } ?: ""

    /** GitHub raw URL linked to a parent account username: `accounts/<USERNAME>` on branch `subscriptions`. */
    fun accountVerifyUrl(account: String, cacheBust: Long = 0L): String? {
        val a = cleanAccount(account)
        if (a.isEmpty()) return null
        val base = "https://raw.githubusercontent.com/$REPO/$BRANCH/accounts/$a"
        return if (cacheBust > 0L) "$base?t=$cacheBust" else base
    }

    /** HTTP 200 body check: empty or any note/date/status is active unless explicitly revoked. */
    fun isActiveBody(body: String?): Boolean {
        val norm = body?.trim()?.lowercase().orEmpty()
        return norm !in REVOKED
    }

    /**
     * Parses a `subs/<CODE>` body supporting controllable subscription durations:
     * - Empty / `lifetime` / `forever` / plain note -> lifetime (`untilMs = 0L`).
     * - Date `YYYY-MM-DD` / `until=YYYY-MM-DD` -> end of that day UTC (`23:59:59.999Z`); ISO `YYYY-MM-DDTHH:mm(:ss)Z` exact.
     * - Duration `30d` / `30 days` / `days=30` / bare integer `30` -> `now + N days`.
     * - `revoked` / `inactive` / `false` / `0` / `off` / `disabled` -> inactive.
     */
    fun parseGrant(body: String?, nowMs: Long): Grant {
        val trimmed = body?.trim().orEmpty()
        val norm = trimmed.lowercase()
        if (norm in REVOKED) return Grant(active = false, sig = norm)
        if (norm.isEmpty() || LIFETIME_RE.containsMatchIn(norm)) return Grant(active = true, untilMs = 0L, sig = norm)
        DATE_RE.find(trimmed)?.let { m ->
            val dateStr = m.groupValues[1]
            val timeStr = m.groupValues[2]
            val until = runCatching {
                if (timeStr.isNotEmpty()) Instant.parse("${dateStr}T$timeStr").toEpochMilli()
                else LocalDate.parse(dateStr).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - 1L
            }.getOrNull()
            if (until != null) return Grant(active = true, untilMs = until, sig = norm)
        }
        val daysMatch = DAYS_RE.find(trimmed)
        val daysVal = when {
            daysMatch != null -> (daysMatch.groupValues[1].ifEmpty { daysMatch.groupValues[2] }).toIntOrNull()
            PLAIN_DAYS_RE.matches(trimmed) -> trimmed.toIntOrNull()
            else -> null
        }
        if (daysVal != null && daysVal > 0) {
            return Grant(active = true, untilMs = nowMs + daysVal * DAY_MS, days = daysVal, sig = norm)
        }
        return Grant(active = true, untilMs = 0L, sig = norm)
    }

    /**
     * Decides if a freshly fetched [grant] unlocks the app right now (prevents re-activating an expired
     * relative duration like `30d` without the owner updating the file text on GitHub).
     */
    fun canActivate(grant: Grant, prevSig: String, effectiveNow: Long): Boolean {
        if (!grant.active) return false
        if (grant.isLifetime) return true
        if (grant.untilMs <= effectiveNow) return false
        if (grant.days > 0 && prevSig.isNotEmpty() && grant.sig == prevSig) return false
        return true
    }

    /** Formats a UTC epoch ms expiry timestamp as `YYYY-MM-DD`. */
    fun formatDateUtc(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toString()

    /** Clock-rollback-safe elapsed trial duration in milliseconds. */
    fun trialElapsedMs(firstLaunchAt: Long, maxSeenAt: Long, now: Long): Long {
        if (firstLaunchAt <= 0L) return 0L
        val effective = maxOf(now, maxSeenAt, firstLaunchAt)
        return (effective - firstLaunchAt).coerceAtLeast(0L)
    }

    /** True when the subscription edition's active subscription OR 30-minute trial has expired. */
    fun isLocked(subRequired: Boolean, subscribed: Boolean, firstLaunchAt: Long, maxSeenAt: Long, now: Long, subUntilMs: Long = 0L): Boolean {
        if (!subRequired) return false
        val effective = maxOf(now, maxSeenAt)
        if (subscribed) return subUntilMs > 0L && effective >= subUntilMs
        if (firstLaunchAt <= 0L) return false
        return trialElapsedMs(firstLaunchAt, maxSeenAt, now) >= TRIAL_MS
    }

    /** Whole trial minutes remaining (30..1, or 0 once expired). */
    fun minutesLeft(firstLaunchAt: Long, maxSeenAt: Long, now: Long): Int {
        val left = TRIAL_MS - trialElapsedMs(firstLaunchAt, maxSeenAt, now)
        if (left <= 0L) return 0
        return ((left + MIN_MS - 1L) / MIN_MS).toInt()
    }

    /** Plain numeric INR amount for a plan (`"₹2,500"` -> `"2500"`). */
    fun planAmount(plan: Plan): String = plan.price.filter { it.isDigit() }

    /** Pre-filled order summary shared via UPI note or share sheet. */
    fun orderMessage(planLabel: String, price: String, account: String): String {
        val accPart = if (account.isNotBlank()) "Account: $account" else "Account: (not signed in)"
        return "puzzels Pro subscription\nPlan: $planLabel ($price)\n$accPart"
    }

    /** Returns a `upi://pay?...` URI when [upiId] is configured, or null otherwise. */
    fun upiUri(plan: Plan, account: String, upiId: String = UPI_ID): String? {
        val pa = upiId.trim()
        if (pa.isEmpty()) return null
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        val note = if (account.isNotBlank()) "puzzels Pro ${plan.id} ($account)" else "puzzels Pro ${plan.id}"
        return "upi://pay?pa=${enc(pa)}&pn=${enc(UPI_PAYEE)}&am=${enc(planAmount(plan))}&cu=INR&tn=${enc(note)}"
    }

    /** Parses an RFC 1123 HTTP `Date` header to UTC epoch ms, rejecting invalid or implausibly old dates. */
    fun parseHttpDate(header: String?): Long? {
        val s = header?.trim().orEmpty()
        if (s.isEmpty()) return null
        val ms = runCatching { ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() ?: return null
        return ms.takeIf { it >= MIN_VALID_SERVER_MS }
    }

    /**
     * When locked, enforce ONLY the 6 premium features (live screen, live camera, take photo,
     * location, notification history, apps). Parent auth, read-only state, rules, lock, ring,
     * wake, messages, files, and one-way audio remain allowed.
     */
    fun allowProxyPath(method: String, rest: String): Boolean = allowProxyRequest(method, rest, null)

    fun allowProxyRequest(method: String, rest: String, body: ByteArray?): Boolean {
        val path = rest.substringBefore("?")
        if (AUTH_PATH_RE.matches(path)) return true
        if (method == "GET") return !BLOCKED_GET_PATHS.matches(path)
        if (method == "POST" && CMD_PATH_RE.matches(path)) {
            val txt = body?.toString(Charsets.UTF_8).orEmpty()
            if (txt.isEmpty() || txt.contains("\\u")) return false
            val cmd = CMD_TYPE_RE.find(txt)?.groupValues?.get(1) ?: return false
            return cmd !in PREMIUM_CMD_TYPES
        }
        if (method == "POST" && CALL_PATH_RE.matches(path)) {
            val txt = body?.toString(Charsets.UTF_8).orEmpty()
            val kind = CALL_KIND_RE.find(txt)?.groupValues?.get(1).orEmpty()
            return kind != "cam" && kind != "scr"
        }
        return true
    }
}
