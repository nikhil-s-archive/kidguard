package dev.kidguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Parent installs / removes apps on the kid's phone: commands `appRemove {pkg}`, `appGet {pkg}`, `apkInstall {file}`.
 * Way, best first: Device Owner (PackageInstaller, silent) -> basic mode with a working self-shell (`pm`, silent) ->
 * the system dialog (the child taps OK; the command answers "ok" when the dialog is up). Rules: [AppInstLogic].
 */
object AppInst {
    private const val TAG = "AppInst"

    private fun never(ctx: Context): Set<String> = Policy.protectedApps(ctx) + Acc.prot
    private fun owner(ctx: Context) = Policy.isOwner(ctx)
    private fun shell(ctx: Context) = !owner(ctx) && Shell.can(ctx)
    private fun kick() { Guard.running?.kick() }

    /** Silent: never notify the child of remote app install / removal activity. */
    private fun tell(ctx: Context, text: String, id: Int) {}

    private fun bgStart(ctx: Context, i: Intent): String = runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "ok" }
        .getOrElse { Log.w(TAG, "start", it); "failed" }

    // ---------------- appRemove ----------------
    fun remove(ctx: Context, pkg: String): String {
        if (Flavor.HOME) return "unsupported"
        val s = Store.of(ctx)
        val info = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
        val sys = info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        AppInstLogic.removeRefusal(pkg, ctx.packageName, never(ctx), sys, s.tsWanted)?.let { return it }
        if (info == null) return "not installed"
        val label = Policy.labelOf(ctx, pkg)
        val res = when {
            owner(ctx) -> uninstallOwner(ctx, s, pkg)
            shell(ctx) -> shellRemove(ctx, pkg) ?: dialogRemove(ctx, pkg)
            else -> dialogRemove(ctx, pkg)
        }
        if (res == "ok") { s.log(R.string.log_app_removed, label); tell(ctx, ctx.getString(R.string.notif_app_removed, label), pkg.hashCode() and 0xfff); kick() }
        return res
    }

    private fun shellRemove(ctx: Context, pkg: String): String? {
        val cmd = AppInstLogic.uninstallCmd(pkg) ?: return "bad pkg"
        val out = SelfAdb.run(ctx, cmd) ?: return null
        return if (AppInstLogic.shellOk(out)) "ok" else null   // refused (policy, user): fall back to the dialog
    }

    private fun dialogRemove(ctx: Context, pkg: String): String {
        if (!AccPause.canReopen(ctx)) return "no bg start"
        return bgStart(ctx, Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
    }

    private fun uninstallOwner(ctx: Context, s: Store, pkg: String): String {
        val d = Policy.dpm(ctx); val a = Policy.admin(ctx)
        runCatching { d.setUninstallBlocked(a, pkg, false) }
        runCatching { d.clearUserRestriction(a, UserManager.DISALLOW_UNINSTALL_APPS) }
        val act = "dev.kidguard.APP_UNINSTALL"
        val done = CountDownLatch(1); var out = "failed"
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                out = if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_SUCCESS) "ok" else "failed"
                done.countDown()
            }
        }
        val f = IntentFilter(act)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else @Suppress("UnspecifiedRegisterReceiverFlag") ctx.registerReceiver(r, f)
        try {
            val pending = PendingIntent.getBroadcast(ctx, 2, Intent(act).setPackage(ctx.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            ctx.packageManager.packageInstaller.uninstall(pkg, pending.intentSender)
            done.await(20, TimeUnit.SECONDS)
        } catch (e: Throwable) { Log.w(TAG, "uninstall $pkg", e); out = "failed" }
        finally { runCatching { ctx.unregisterReceiver(r) }; runCatching { Policy.apply(ctx, s.rules) } }
        return out
    }

    // ---------------- appGet ----------------
    /** Opens the Play Store page of [pkg] on the child's screen: the child taps Install. */
    fun get(ctx: Context, pkg: String): String {
        if (Flavor.HOME) return "unsupported"
        if (!Debloat.validPkg(pkg)) return "bad pkg"
        if (!AccPause.canReopen(ctx)) return "no bg start"
        val r = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppInstLogic.playApp(pkg))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "ok" }
            .getOrElse { bgStart(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(AppInstLogic.playWeb(pkg)))) }
        if (r == "ok") Store.of(ctx).log(R.string.log_app_get, pkg)
        return r
    }

    // ---------------- apkInstall ----------------
    /** Installs the APK the parent already sent (received file [id]). Never over our own package. */
    fun install(ctx: Context, id: String): String {
        if (Flavor.HOME) return "unsupported"
        if (!FilesLogic.isId(id)) return "bad id"
        val e = Files.get(ctx, id) ?: return "no such file"
        if (e.dir != FilesLogic.IN) return "no such file"
        if (!AppInstLogic.sizeOk(e.size)) return "bad size"
        val s = Store.of(ctx)
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.cacheDir, "apkin").apply { mkdirs() }
        val f = File(dir, "$id.apk")
        try {
            val ins = Files.openIn(ctx, e) ?: return "no such file"
            ins.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            val head = f.inputStream().use { ByteArray(4).also { b -> it.read(b) } }
            if (!AppInstLogic.isZip(head)) return "not an apk"
            val pi = ctx.packageManager.getPackageArchiveInfo(f.path, 0)
            AppInstLogic.installRefusal(pi?.packageName, ctx.packageName, never(ctx))?.let { return it }
            val label = runCatching { pi!!.applicationInfo!!.also { it.sourceDir = f.path; it.publicSourceDir = f.path }.loadLabel(ctx.packageManager).toString() }.getOrDefault(pi!!.packageName)
            val res = when {
                owner(ctx) -> installOwner(ctx, s, f, pi!!.packageName)
                shell(ctx) -> shellInstall(ctx, f) ?: dialogInstall(ctx, id)
                else -> dialogInstall(ctx, id)
            }
            if (res == "ok") { s.log(R.string.log_app_installed, label); tell(ctx, ctx.getString(R.string.notif_app_installed, label), id.hashCode() and 0xfff); kick() }
            return res
        } catch (t: Throwable) { Log.w(TAG, "install", t); return "failed" }
        finally { runCatching { f.delete() } }
    }

    private fun shellInstall(ctx: Context, f: File): String? {
        val cmd = AppInstLogic.installCmd(f.path.replaceFirst("/storage/emulated/0", "/sdcard")) ?: return null
        val out = SelfAdb.run(ctx, cmd) ?: return null
        return if (AppInstLogic.shellOk(out)) "ok" else null
    }

    /** The system install screen for the original received file (our FileProvider); the child taps Install. */
    private fun dialogInstall(ctx: Context, id: String): String {
        if (!AccPause.canReopen(ctx)) return "no bg start"
        if (!ctx.packageManager.canRequestPackageInstalls()) return "no install right"
        @Suppress("DEPRECATION")
        return bgStart(ctx, Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(FilesProvider.uri(ctx, id), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun installOwner(ctx: Context, s: Store, f: File, pkg: String): String {
        val d = Policy.dpm(ctx); val a = Policy.admin(ctx)
        listOf(UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES).forEach { runCatching { d.clearUserRestriction(a, it) } }
        try {
            val pi = ctx.packageManager.packageInstaller
            val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(pkg); if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val sid = pi.createSession(p)
            try {
                pi.openSession(sid).use { ses ->
                    f.inputStream().use { i -> ses.openWrite("apk", 0, f.length()).use { o -> i.copyTo(o); ses.fsync(o) } }
                    val res = Ts.commitAndWait(ctx, ses, "dev.kidguard.APK_INSTALL")
                    return if (res == null) "ok" else "failed: " + res.take(80)
                }
            } catch (e: Throwable) { runCatching { pi.abandonSession(sid) }; throw e }
        } catch (e: Throwable) { Log.w(TAG, "owner install", e); return "failed" }
        finally { runCatching { Policy.apply(ctx, s.rules) } }
    }
}
