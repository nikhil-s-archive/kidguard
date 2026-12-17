package dev.kidguard

/**
 * "Mở gấp app" (owner 2026-11-25): the child opens an app that refuses to run while accessibility / debugging / the adb
 * port / the VPN is on, without waiting for the parent. While allowed, the app is laid over every pause list
 * ([overlay], read through Store.rules), so the existing pause paths do the work and still resume when it leaves.
 * Pure part, unit-tested (UrgentLogicTest). Android side: [Urgent].
 */
object UrgentLogic {
    const val PER_DAY = 2
    const val WINDOW_MS = 30 * 60_000L

    /** The urgent app while its window is open, else null. */
    fun active(pkg: String?, until: Long, now: Long): String? = if (!pkg.isNullOrEmpty() && now < until && until - now <= WINDOW_MS + 60_000) pkg else null

    /** [r] with [pkg] on every pause list (a no-op copy when all already have it). */
    fun overlay(r: Rules, pkg: String): Rules =
        if (pkg in r.accPause && pkg in r.devPause && pkg in r.tcpPause && pkg in r.vpnPause) r
        else r.copy(accPause = r.accPause + pkg, devPause = r.devPause + pkg, tcpPause = r.tcpPause + pkg, vpnPause = r.vpnPause + pkg)

    /** Uses left today; [uses] = "yyyy-MM-dd:n" of the last day used. */
    fun left(uses: String, day: String): Int {
        val (d, n) = uses.split(':').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        return if (d != day) PER_DAY else (PER_DAY - n).coerceAtLeast(0)
    }
    fun used(uses: String, day: String): String = "$day:${PER_DAY - left(uses, day) + 1}"

    /**
     * Why [pkg] can't be opened urgently, or null = it can. [never] = browsers, launchers, Settings, app stores (an open
     * door to everything else); [blocked] = the parent blocked it (urgent must never be a way around a block).
     */
    fun refuse(on: Boolean, pkg: String, self: String, blocked: Boolean, never: Set<String>, leftToday: Int): String? = when {
        !on -> "off"
        pkg.isEmpty() || pkg == self || pkg.startsWith("$self.") -> "self"
        blocked -> "blocked"
        pkg in never || BasicLogic.isSettingsPkg(pkg) -> "never"
        leftToday <= 0 -> "used"
        else -> null
    }
}
