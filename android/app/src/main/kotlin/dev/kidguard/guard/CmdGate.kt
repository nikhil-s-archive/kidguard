package dev.kidguard

/**
 * Commands that could take the phone away from its parents need the parent PIN (or an Authenticator code) in the
 * command itself, checked here on the phone, whatever the route (LAN, relay). Owner 2026-11-11: a leaked parent link
 * (forwarded chat, screenshot, shared browser) must not be enough to release / unpair / re-point the phone.
 * openPairing too: a leaked link can watch the screen, so it could read the code and pair a device of its own.
 * Wire: protocol "Commands" > "PIN-gated commands". Everything else (lock, ring, rules, bonus...) stays one tap.
 */
object CmdGate {
    val GATED = setOf(
        "release", "unpairAll", "unpair", "clearData", "reboot", "relay", "tailscaleOff", "openPairing",
        "totpSet", "tgSet", "tgCode", "tgOff", "pinSet", "pinResetCancel", "adbShell", "appRemove", "apkInstall", "adbTcp", "aiToken", "selfOpen",
    )

    /** "Forgot the PIN": a new PIN set without the old one applies after this, with an alert to every parent at once. */
    const val RESET_MS = 24 * 3_600_000L

    private fun norm(u: String) = u.trim().trimEnd('/')

    /**
     * True when [type] needs the PIN. `relay` with the URL it already has only hands out the existing relay link
     * (the page learns it on LAN: `core.js` learnAddrs), so only a change of URL (incl. "" = off) is gated, and `renew` (new id + token: cuts every old link) always.
     * `adbTcp` needs it only with [on] = true (owner 2026-11-15: closing the port only reduces risk).
     */
    fun needs(type: String, url: String? = null, relayUrl: String = "", renew: Boolean = false, on: Boolean = true): Boolean =
        type in GATED && !((type == "adbTcp" || type == "selfOpen") && !on) && (renew || !(type == "relay" && url != null && norm(url) == norm(relayUrl) && relayUrl.isNotBlank()))

    /** A valid new PIN (4–8 digits) or null. */
    fun newPin(s: String?): String? = s?.filter { it.isDigit() }?.takeIf { it.length in 4..8 && it.length == s.trim().length }

    /** Command selfOpen: how long the KidGuard app-info page stays open (basic mode closes it otherwise). */
    const val SELF_OPEN_MS = 5 * 60_000L

    /** The parent's selfOpen window is running (a clock moved far ahead never makes it longer). */
    fun selfOpen(until: Long, now: Long) = now < until && until - now <= SELF_OPEN_MS

    /** A pending "forgot PIN" reset is due. */
    fun resetDue(at: Long, now: Long) = at > 0 && now >= at
}
