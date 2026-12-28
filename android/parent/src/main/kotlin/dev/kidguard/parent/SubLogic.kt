package dev.kidguard.parent

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Pure subscription / 2-hour trial rules for the `sub` flavor (`kidguard-parents-sub.apk`). Unit-tested in SubTest. */
object SubLogic {
    const val HOUR_MS = 60L * 60L * 1000L
    const val DAY_MS = 24L * HOUR_MS
    const val TRIAL_HOURS = 2
    const val TRIAL_MS = TRIAL_HOURS * HOUR_MS
    const val REPO = "nikhil-s-archive/kidguard"
    const val BRANCH = "subscriptions"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"   // no 0/O/1/I
    private val CODE_RE = Regex("^KG-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$")
    private val REVOKED = setOf("revoked", "inactive", "false", "0", "off", "disabled")
    private val BLOCKED_GET_PATHS = Regex("^/(api/(listen|screen|mjpeg|screen-audio|call)|c/[^/]+/(frame|file|live|call))$")
    private val DATE_RE = Regex("""(?:^|[\s,;])(?:until\s*=\s*)?(\d{4}-\d{2}-\d{2})(?:T(\d{2}:\d{2}(?::\d{2})?Z))?(?=$|[\s,;])""", RegexOption.IGNORE_CASE)
    private val DAYS_RE = Regex("""(?:^|[\s,;])(?:days\s*=\s*(\d{1,5})|(\d{1,5})\s*d(?:ays?)?)(?=$|[\s,;])""", RegexOption.IGNORE_CASE)
    private val PLAIN_DAYS_RE = Regex("""^\d{1,5}$""")
    private val LIFETIME_RE = Regex("""(?:^|[\s,;])(lifetime|forever|permanent|unlimited)(?=$|[\s,;])""", RegexOption.IGNORE_CASE)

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

    /** True when the subscription edition's active subscription OR 2-hour trial has expired. */
    fun isLocked(subRequired: Boolean, subscribed: Boolean, firstLaunchAt: Long, maxSeenAt: Long, now: Long, subUntilMs: Long = 0L): Boolean {
        if (!subRequired) return false
        val effective = maxOf(now, maxSeenAt)
        if (subscribed) return subUntilMs > 0L && effective >= subUntilMs
        if (firstLaunchAt <= 0L) return false
        return trialElapsedMs(firstLaunchAt, maxSeenAt, now) >= TRIAL_MS
    }

    /** Whole trial hours remaining (2, 1, or 0 once expired). */
    fun hoursLeft(firstLaunchAt: Long, maxSeenAt: Long, now: Long): Int {
        val left = TRIAL_MS - trialElapsedMs(firstLaunchAt, maxSeenAt, now)
        if (left <= 0L) return 0
        return ((left + HOUR_MS - 1L) / HOUR_MS).toInt()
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
