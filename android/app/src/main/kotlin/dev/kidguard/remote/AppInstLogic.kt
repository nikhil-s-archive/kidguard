package dev.kidguard

/** Pure rules of the remote install / uninstall commands (`appRemove`, `appGet`, `apkInstall`), see [AppInst]. Unit-tested. */
object AppInstLogic {
    private val PATH = Regex("/[A-Za-z0-9_./-]{1,300}")
    const val MAX_APK = 400L * 1024 * 1024

    /** Null = allowed, else the short answer. [never] = protected apps (Acc.prot / never-hide), [tsInUse] = Tailscale set up through us. */
    fun removeRefusal(pkg: String, self: String, never: Set<String>, isSystem: Boolean, tsInUse: Boolean): String? = when {
        !Debloat.validPkg(pkg) -> "bad pkg"
        !Debloat.canClear(pkg, self, never) || (pkg == TsLogic.PKG && tsInUse) -> "protected"
        isSystem -> "system app"
        else -> null
    }

    /** Package inside an APK the parent sent: never one of ours, never a protected app. */
    fun installRefusal(pkg: String?, self: String, never: Set<String>): String? = when {
        pkg == null || !Debloat.validPkg(pkg) -> "not an apk"
        !Debloat.canClear(pkg, self, never) -> "protected"
        else -> null
    }

    /** A zip starts with "PK\u0003\u0004". */
    fun isZip(head: ByteArray) = head.size >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4b.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()

    fun sizeOk(n: Long) = n in 1..MAX_APK

    /** Shell lines (`pm` as shell uid). Uninstall without -k: the data goes too. Null for anything that is not a plain package / path. */
    fun uninstallCmd(pkg: String): String? = if (Debloat.validPkg(pkg)) "pm uninstall --user 0 $pkg" else null
    fun installCmd(path: String): String? = if (PATH.matches(path) && !path.contains("..")) "pm install -r $path" else null
    fun shellOk(out: String?) = out != null && out.lines().any { it.trim().equals("Success", ignoreCase = true) }

    fun playApp(pkg: String) = "market://details?id=$pkg"
    fun playWeb(pkg: String) = "https://play.google.com/store/apps/details?id=$pkg"

    /** A Play Store link or a package name pasted by the parent -> package, or null. (Same rule as the page.) */
    fun pkgOf(s: String): String? {
        val t = s.trim()
        val m = Regex("[?&]id=([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)").find(t)
        val p = m?.groupValues?.get(1) ?: t
        return p.takeIf { Debloat.validPkg(it) }
    }
}
