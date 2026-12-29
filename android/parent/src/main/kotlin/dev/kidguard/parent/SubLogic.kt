package dev.kidguard.parent

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Pure subscription / 30-minute trial rules for the `sub` flavor (`kidguard-parents-sub.apk`). Unit-tested in SubTest. */
object SubLogic {
    const val MIN_MS = 60L * 1000L
    const val HOUR_MS = 60L * MIN_MS
    const val DAY_MS = 24L * HOUR_MS
    const val TRIAL_MIN = 30
    const val TRIAL_MS = TRIAL_MIN * MIN_MS
    const val REPO = "nikhil-s-archive/kidguard"
    const val BRANCH = "subscriptions"
    private const val COUPON_SALT = "kgsub:"
    /** Salted SHA-256 hash of the reusable phone-bound session master key (`sha256("kgsub:" + normalizedKey)`). */
    private const val MASTER_KEY_HASH = "65555e631a41f9b68248bc44f77fa4bd1c5f2e8fdf4e703e3961bed7d3c494ba"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"   // no 0/O/1/I
    private val CODE_RE = Regex("^KG-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$")
    private val ACCOUNT_RE = Regex("^[a-z0-9][a-z0-9._@-]{2,63}$")
    private val COUPON_RE = Regex("^[A-Z0-9-]{4,32}$")
    private val REVOKED = setOf("revoked", "inactive", "false", "0", "off", "disabled")
    private val BLOCKED_GET_PATHS = Regex("^/(api/(listen|screen|mjpeg|screen-audio|call)|c/[^/]+/(frame|file|live|call))$")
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

    /** True when [raw] matches the salted SHA-256 master key hash (constant-time check). */
    fun isMasterKey(raw: String?): Boolean {
        val h = couponHash(raw.orEmpty())
        if (h.isEmpty()) return false
        return MessageDigest.isEqual(h.toByteArray(Charsets.US_ASCII), MASTER_KEY_HASH.toByteArray(Charsets.US_ASCII))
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
     * Parsed `subs/<CODE>` file from the `subscriptions` branch:
     * - [active] = false if explicitly revoked (`revoked`, `inactive`, `false`, `0`, `off`, `disabled`).
     * - [untilMs] = UTC epoch ms when subscription expires (`0L` = lifetime / no expiry).
     * - [days] = duration in days when specified as a relative duration (`30d`, `days=30`, `30`).
     * - [sig] = normalized body text (prevents re-activating an already-expired relative duration without updating the file).
     */
    data class Grant(val active: Boolean, val untilMs: Long = 0L, val days: Int = 0, val sig: String = "") {
        val isLifetime: Boolean get() = active && untilMs == 0L
    }

    /** Formats 12 random bytes into a unique readable code: `KG-XXXX-XXXX-XXXX`. */
    fun makeCode(randomBytes: ByteArray): String {
        require(randomBytes.size >= 12) { "need at least 12 bytes" }
        val chars = CharArray(12) { i -> ALPHABET[(randomBytes[i].toInt() and 0xff) % ALPHABET.length] }
        val s = String(chars)
        return "KG-${s.substring(0, 4)}-${s.substring(4, 8)}-${s.substring(8, 12)}"
    }

    /** Uppercases, trims, and validates a user code; returns "" if malformed. */
    fun cleanCode(raw: String?): String = raw?.trim()?.uppercase()?.takeIf { CODE_RE.matches(it) } ?: ""

    /** Lowercases, trims, and validates a parent account username (matches relay AUTH_USER); returns "" if invalid. */
    fun cleanAccount(raw: String?): String = raw?.trim()?.lowercase()?.takeIf { ACCOUNT_RE.matches(it) && !it.contains("..") } ?: ""

    /**
     * GitHub raw URL for a user's subscription marker file on the `subscriptions` branch.
     * To activate a user, add a file `subs/<CODE>` on branch `subscriptions` (empty or with a note).
     */
    fun verifyUrl(code: String, cacheBust: Long = 0L): String {
        val c = cleanCode(code)
        require(c.isNotEmpty()) { "invalid subscription code" }
        val base = "https://raw.githubusercontent.com/$REPO/$BRANCH/subs/$c"
        return if (cacheBust > 0L) "$base?t=$cacheBust" else base
    }

    /** Optional GitHub raw URL linked to a parent account username: `accounts/<USERNAME>` on branch `subscriptions`. */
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

    /**
     * When the trial is expired and unsubscribed, allow only read-only GETs so the app opens without error popups;
     * block all mutations and live streams / files / calls / frames.
     */
    fun allowProxyPath(method: String, rest: String): Boolean {
        if (method != "GET") return false
        val path = rest.substringBefore("?")
        return !BLOCKED_GET_PATHS.matches(path)
    }
}
