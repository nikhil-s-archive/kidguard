package dev.kidguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Pure parts of the self-update (unit-tested). */
object UpdateLogic {
    const val REPO = "nikhil-s-archive/kidguard"
    const val GH = "https://github.com"
    const val LATEST = "$GH/$REPO/releases/latest"
    const val VERSION_TXT_URL = "$LATEST/download/${Release.VERSION_TXT}"
    const val LATEST_MANIFEST_URL = "$LATEST/download/${Release.MANIFEST}"
    const val LATEST_APK_URL = "$LATEST/download/kidguard.apk"
    const val DAY_MS = 24 * 3_600_000L
    const val RETRY_MS = 3_600_000L
    const val ADB_STAGE = "/data/local/tmp/kg-upd.apk"
    const val ADB_LOG = "/data/local/tmp/kg-upd.log"

    /** "0.9.0" from a `Location: …/releases/tag/v0.9.0` redirect, or null. */
    fun tagFromLocation(loc: String?): String? = Release.tagFromLocation(loc)

    /** True when [a] is a higher dotted version than [b] ("0.10.0" > "0.9.3"); junk compares as 0. */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }

    fun apkUrl(tag: String, name: String) = "$GH/$REPO/releases/download/v$tag/$name"
    fun apkUrlRaw(tag: String, name: String) = "$GH/$REPO/releases/download/$tag/$name"

    /** Candidate asset URLs for a tag (`v2.9`, `2.9`, then `/releases/latest/download/...`). */
    fun tagUrls(tag: String, name: String): List<String> =
        listOf(apkUrl(tag, name), apkUrlRaw(tag, name), "$LATEST/download/$name").distinct()

    /** Parses `pm install -r` output: true = Success, false = Failure/Error/Exception, null = empty / still running. */
    fun adbInstallResult(out: String?): Boolean? {
        if (out.isNullOrBlank()) return null
        val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.equals("Success", ignoreCase = true) }) return true
        if (lines.any { it.contains("Failure", ignoreCase = true) || it.contains("Exception", ignoreCase = true) || it.contains("Error:", ignoreCase = true) }) return false
        return null
    }

    /** Whether [Update.maybe] should start an automatic background check/install right now. */
    fun shouldCheck(autoUpdate: Boolean, waitingSince: Long, lastDoneAt: Long, triedAt: Long, now: Long, screenOn: Boolean): Boolean {
        if (!autoUpdate) return false
        if (waitingSince > 0L) return installNow(false, screenOn, now - waitingSince)
        if (now - lastDoneAt < DAY_MS) return false
        return now - triedAt >= RETRY_MS
    }

    /** The OS refuses quiet self-updates for good (HyperOS PKMSImpl.assertCallerAndPackage), not a one-off failure. */
    fun quietDenied(msg: String) = msg.contains("Permission denied", ignoreCase = true)

    /**
     * Install the downloaded update now? The install replaces the process (the kid launcher restarts, a listen / screen
     * session ends), so the daily automatic one waits for the screen to be off; the parent's own "update" ([force]) and
     * a phone whose screen never goes off for [DAY_MS] do not wait.
     */
    fun installNow(force: Boolean, screenOn: Boolean, waitedMs: Long): Boolean = force || !screenOn || waitedMs >= DAY_MS
}

/**
 * Self-update from GitHub releases. Once a day (rule `autoUpdate`) or on the parent's `update` command: read the latest
 * tag, download `kidguard.apk` + verify it against `version.json`, then install. Device Owner installs silently (the process is
 * replaced, [Boot] restarts the guard and it re-applies the policy); basic mode can't, so the child gets a notification
 * and a button in [MainActivity] that opens the system installer. Android itself refuses an APK signed with another key.
 */
object Update {
    private const val TAG = "KidGuard"
    private const val ACTION = "dev.kidguard.UPDATE_STATUS"
    const val ACTION_INSTALL = "dev.kidguard.UPDATE_INSTALL"
    private val busy = AtomicBoolean(false)
    @Volatile private var triedAt = 0L
    @Volatile var latest = ""; private set
    @Volatile var status = ""; private set      // "", "checking", "downloading", "installing", "ready" (basic: waits for the child), "failed"
    @Volatile var err = ""; private set
    /** Download progress 0..100 while "downloading", -1 = size unknown (state `update.pct`). */
    @Volatile var pct = -1; private set
    /**
     * Someone is looking at KidGuard and asked for the update (MainActivity "Kiểm tra cập nhật"): the quiet install gets
     * a short wait, and the child-confirmed install starts from the screen as soon as the download is "ready"
     * (MainActivity.onResume too: the poll dies when the screen is left). Owner 2026-11-18: downloaded, then nothing
     * until he went home, came back and tapped "Cập nhật" again.
     */
    var wanted: Boolean   // 10 min: a check that ended "up to date" must not open a confirm screen days later (review 2026-11-18)
        get() = System.currentTimeMillis() - wantedAt < 10 * 60_000L
        set(v) { wantedAt = if (v) System.currentTimeMillis() else 0L }
    @Volatile private var wantedAt = 0L
    /** The child-confirmed install session in flight (-1 none): a new one abandons it, so covered screens leave no staged APKs. */
    @Volatile var uiSession = -1; private set
    private val uiStarting = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Sessions we abandoned for a newer one: their ABORTED is not the child's answer. */
    val abandoned: MutableSet<Int> = java.util.Collections.synchronizedSet(HashSet())
    /**
     * The system "Update this app?" screen from [UpdateReceiver]. Android 14+ may refuse to start it from that
     * broadcast (background activity start), so MainActivity starts it itself: at once when it is showing
     * ([showConfirm] set), else on its next onResume. [confirmAt] = when it came (a stale one is dropped after 10 min).
     */
    @Volatile var confirm: Intent? = null
    @Volatile var confirmAt = 0L
    @Volatile var showConfirm: ((Intent) -> Unit)? = null
    /** Counts [start] runs, so a UI that polls [status] can tell a fresh result from a stale one. */
    @Volatile var runs = 0; private set
    /** True while the owner install session runs: [Policy.apply] then leaves the install restrictions lifted. */
    @Volatile var installing = false; private set
    /** A verified download waits for the screen to go off (UpdateLogic.installNow); since when (0 = not waiting). Memory only: a restart checks again within the hour. */
    @Volatile private var waitingSince = 0L
    private fun screenOn(ctx: Context) = ctx.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)
    fun apk(ctx: Context) = File(ctx.filesDir, "update.apk")
    fun current() = BuildConfig.VERSION_NAME

    fun stateJson(ctx: Context): JSONObject {
        val p = prefs(ctx)
        if (latest.isEmpty()) latest = p.getString("latest", "") ?: ""
        // left over from an install that replaced this process (or an older download): not needed any more
        if (!busy.get() && apk(ctx).exists() && !UpdateLogic.newer(p.getString("apkTag", "") ?: "", current())) apk(ctx).delete()
        // "ready" = basic mode waiting for the child's tap; an owner phone installs on its own
        if (status.isEmpty() && waitingSince == 0L && apk(ctx).exists() && UpdateLogic.newer(latest, current()) && !Policy.isOwner(ctx)) status = "ready"   // waiting = the quiet install waits for screen off
        return JSONObject().put("latest", latest).put("status", status).put("err", err).put("checkedAt", p.getLong("at", 0)).put("pct", if (status == "downloading") pct else -1)
    }

    /** From the guard tick: at most once a day (retries hourly on failure), on its own thread. */
    fun maybe(ctx: Context, r: Rules, now: Long) {
        if (!r.autoUpdate) return
        // downloaded and checked, waiting for the screen to go off: this runs once a minute then (Guard tick)
        if (waitingSince > 0) {
            if (UpdateLogic.installNow(false, screenOn(ctx), now - waitingSince)) start(ctx, false)
            return
        }
        if (!UpdateLogic.shouldCheck(r.autoUpdate, waitingSince, prefs(ctx).getLong("at", 0), triedAt, now, screenOn(ctx))) return
        triedAt = now; start(ctx, false)
    }

    /** [force] = the parent asked: also install a download that is already waiting (basic: notify again). */
    fun start(ctx: Context, force: Boolean): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        runs++
        val app = ctx.applicationContext
        Thread({
            try { run(app, force) } catch (e: Throwable) { Log.e(TAG, "update", e); status = "failed"; err = errText(app, e); waitingSince = 0 }   // back to the hourly throttle
            finally { busy.set(false) }
        }, "update").start()
        return true
    }

    private fun run(ctx: Context, force: Boolean) {
        status = "checking"; err = ""
        if (force) prefs(ctx).edit().remove("badTag").apply()   // parent explicitly asked: retry even if an earlier build of this tag was bad
        val tag = check(ctx)
        prefs(ctx).edit().putString("latest", tag).apply()
        latest = tag
        // "at" (the once-a-day mark) only after a full success: a failed download/install retries in an hour (triedAt)
        val done = { prefs(ctx).edit().putLong("at", System.currentTimeMillis()).apply() }
        if (!UpdateLogic.newer(tag, current())) { status = ""; waitingSince = 0; apk(ctx).delete(); done(); return }
        // a release whose APK we already rejected (wrong package / versionCode): don't download it again every day
        if (prefs(ctx).getString("badTag", "") == tag) { status = "failed"; err = ctx.getString(R.string.upd_err_bad_tag, tag); done(); return }
        val f = apk(ctx)
        if (!f.exists() || prefs(ctx).getString("apkTag", "") != tag) {
            status = "downloading"; pct = -1
            download(ctx, tag, f); prefs(ctx).edit().putString("apkTag", tag).apply()
        }
        try { verifyPackage(ctx, f) } catch (e: IllegalStateException) { prefs(ctx).edit().putString("badTag", tag).apply(); done(); throw e }
        // an install that needs nobody (owner, basic quiet self-update, or self-adb pm install) restarts the app: not in the middle of the child's use
        // HyperOS refused a quiet self-update once ("MIUILOG- assertCallerAndPackage ... Permission denied", Poco 2026-11-20):
        // don't try again on this OS build (each try costs a Play Protect scan + a dead session); use self-adb or ask instead
        val owner = Policy.isOwner(ctx)
        val quietOk = prefs(ctx).getString("quietNo", "") != Build.FINGERPRINT
        val quietCan = !owner && quietOk && Build.VERSION.SDK_INT >= 31 && ctx.packageManager.canRequestPackageInstalls()
        val adbCan = !owner && Shell.can(ctx)
        val silent = owner || quietCan || adbCan
        val now = System.currentTimeMillis()
        if (silent && !UpdateLogic.installNow(force, screenOn(ctx), if (waitingSince > 0) now - waitingSince else 0)) {
            if (waitingSince == 0L) { waitingSince = now; Log.i(TAG, "update $tag ready, installs when the screen is off") }
            status = ""; return   // no done(): [maybe] comes back
        }
        waitingSince = 0
        prefs(ctx).edit().putString("from", current()).commit()   // the new version's first screen says "updated to"
        if (owner) { status = "installing"; installSilently(ctx, f) }
        else if (quietCan && installQuiet(ctx, f)) status = ""
        else if (adbCan && installViaAdb(ctx, f)) status = ""
        else {
            status = "ready"
            // the parent asked: open the system "Update?" screen now; a blocked background start opens on next MainActivity
            if (force) { wanted = true; installInteractive(ctx) }
        }
        done()
        if (force) Log.i(TAG, "update to $tag requested by parent")
    }

    /** The latest version: read `version.txt` from the latest release first; fall back to the `/releases/latest` tag redirect. */
    private fun check(ctx: Context): String {
        val fromTxt = runCatching {
            val c = URL(UpdateLogic.VERSION_TXT_URL).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true; c.connectTimeout = 15_000; c.readTimeout = 15_000
            try {
                if (c.responseCode == 200) dev.kidguard.Release.versionFromTxt(c.inputStream.use { String(it.readBytes().take(1024).toByteArray()) })
                else null
            } finally { c.disconnect() }
        }.getOrNull()
        if (fromTxt != null) return fromTxt
        val c = URL(UpdateLogic.LATEST).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false; c.connectTimeout = 15_000; c.readTimeout = 15_000; c.requestMethod = "HEAD"
        try {
            if (c.responseCode !in 300..399) throw IllegalStateException(ctx.getString(R.string.upd_err_github, c.responseCode))
            return UpdateLogic.tagFromLocation(c.getHeaderField("Location")) ?: throw IllegalStateException(ctx.getString(R.string.upd_err_version))
        } finally { c.disconnect() }
    }

    private fun get(ctx: Context, url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000; c.instanceFollowRedirects = true
        if (c.responseCode != 200) { val code = c.responseCode; c.disconnect(); throw IllegalStateException(ctx.getString(R.string.err_http, code)) }
        return c
    }

    private fun openFirst(ctx: Context, urls: List<String>): HttpURLConnection {
        var last: Throwable? = null
        for (url in urls) {
            try { return get(ctx, url) } catch (e: Throwable) { last = e }
        }
        throw last ?: IllegalStateException(ctx.getString(R.string.err_generic))
    }

    private fun download(ctx: Context, tag: String, f: File) {
        val manifestConn = openFirst(ctx, UpdateLogic.tagUrls(tag, dev.kidguard.Release.MANIFEST))
        val manifestBody = try { manifestConn.inputStream.use { String(it.readBytes()) } } finally { manifestConn.disconnect() }
        val want = dev.kidguard.Release.shaIn(manifestBody, "kidguard.apk")
            ?: throw IllegalStateException(ctx.getString(R.string.err_sha_read))
        val tmp = File(f.parentFile, "update.part"); val md = MessageDigest.getInstance("SHA-256")
        try {
            val c = openFirst(ctx, UpdateLogic.tagUrls(tag, "kidguard.apk"))
            try {
                val total = c.contentLengthLong; var got = 0L
                c.inputStream.use { i -> tmp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n); o.write(buf, 0, n)
                        got += n; if (total > 0) pct = (got * 100 / total).toInt().coerceIn(0, 100)
                    }
                } }
            } finally { c.disconnect() }
        } catch (e: Throwable) { tmp.delete(); throw e }
        if (md.digest().joinToString("") { "%02x".format(it) } != want) { tmp.delete(); throw IllegalStateException(ctx.getString(R.string.upd_err_sha)) }
        if (!tmp.renameTo(f)) throw IllegalStateException(ctx.getString(R.string.upd_err_save))
    }

    /** Same package, higher versionCode; the signature is checked by Android at install. */
    @Suppress("DEPRECATION")
    private fun verifyPackage(ctx: Context, f: File) {
        val pi = ctx.packageManager.getPackageArchiveInfo(f.path, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) pi?.longVersionCode ?: 0 else (pi?.versionCode ?: 0).toLong()
        if (pi?.packageName != ctx.packageName || code <= BuildConfig.VERSION_CODE) {
            Log.w(TAG, "update invalid: pkg=${pi?.packageName} code=$code cur=${BuildConfig.VERSION_CODE}")
            f.delete()
            val why = if (pi?.packageName != ctx.packageName) " (${pi?.packageName ?: "?"})" else " (code $code <= ${BuildConfig.VERSION_CODE})"
            throw IllegalStateException(ctx.getString(R.string.upd_err_invalid) + why)
        }
    }

    private fun session(ctx: Context, f: File): Pair<PackageInstaller, Int> {
        val pi = ctx.packageManager.packageInstaller
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(p)
        try { pi.openSession(id).use { s -> f.inputStream().use { i -> s.openWrite("kg", 0, f.length()).use { o -> i.copyTo(o); s.fsync(o) } } } }
        catch (e: Throwable) { runCatching { pi.abandonSession(id) }; throw e }
        return pi to id
    }

    private fun installSilently(ctx: Context, f: File) {
        val d = Policy.dpm(ctx); val a = Policy.admin(ctx)
        // as for Tailscale: the owner's own session is refused while "no installs" is set; the policy comes back in
        // finally, or (the usual case: this process is replaced) when the new Guard starts
        installing = true
        listOf(UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES).forEach { runCatching { d.clearUserRestriction(a, it) } }
        try {
            val (pi, id) = session(ctx, f)
            val res = pi.openSession(id).use { s -> Ts.commitAndWait(ctx, s, "dev.kidguard.SELF_UPDATE") }
            if (res == ctx.getString(R.string.err_timeout)) { Log.i(TAG, "owner update still running after wait"); status = ""; return }
            if (res != null) { runCatching { pi.abandonSession(id) }; throw IllegalStateException(ctx.getString(R.string.err_install, res)) }
            status = ""
        } finally { installing = false; runCatching { Policy.apply(ctx, Store.of(ctx).rules) } }
    }

    /**
     * Basic mode with self-adb: stage the verified APK in /data/local/tmp and run `pm install -r` detached from our
     * process (survives the SIGHUP when Android kills KidGuard to replace it). Returns true on success or still-running.
     */
    private fun installViaAdb(ctx: Context, f: File): Boolean {
        val extDir = ctx.getExternalFilesDir(null) ?: return false
        val extApk = File(extDir, "update.apk")
        val src = extApk.path.replaceFirst("/storage/emulated/0", "/sdcard")
        if (!Regex("/[A-Za-z0-9_./-]{1,300}").matches(src) || src.contains("..")) return false
        return try {
            f.inputStream().use { i -> extApk.outputStream().use { o -> i.copyTo(o) } }
            val expected = extApk.length()
            val staged = SelfAdb.run(ctx, "rm -f ${UpdateLogic.ADB_STAGE} ${UpdateLogic.ADB_LOG} && cp '$src' ${UpdateLogic.ADB_STAGE} && stat -c %s ${UpdateLogic.ADB_STAGE}")
            val got = staged?.lines()?.lastOrNull()?.trim()?.toLongOrNull() ?: -1L
            if (got != expected) {
                Log.w(TAG, "adb update stage mismatch: got=$got expected=$expected")
                SelfAdb.run(ctx, "rm -f ${UpdateLogic.ADB_STAGE}")
                return false
            }
            status = "installing"
            SelfAdb.run(ctx, "(trap '' HUP; pm install -r ${UpdateLogic.ADB_STAGE} > ${UpdateLogic.ADB_LOG} 2>&1; rm -f ${UpdateLogic.ADB_STAGE}) </dev/null >/dev/null 2>&1 &")
            // On success, Android kills this process mid-sleep and Boot restarts the new version.
            for (i in 0 until 15) {
                Thread.sleep(2_000)
                val out = SelfAdb.run(ctx, "cat ${UpdateLogic.ADB_LOG} 2>/dev/null")
                when (UpdateLogic.adbInstallResult(out)) {
                    true -> { SelfAdb.run(ctx, "rm -f ${UpdateLogic.ADB_LOG}"); return true }
                    false -> {
                        Log.w(TAG, "adb update failed: ${out?.take(200)}")
                        SelfAdb.run(ctx, "rm -f ${UpdateLogic.ADB_STAGE} ${UpdateLogic.ADB_LOG}")
                        return false
                    }
                    null -> Unit
                }
            }
            Log.i(TAG, "adb update still running after 30 s")
            true
        } catch (e: Throwable) {
            Log.w(TAG, "adb update", e)
            runCatching { SelfAdb.run(ctx, "rm -f ${UpdateLogic.ADB_STAGE} ${UpdateLogic.ADB_LOG}") }
            false
        } finally {
            runCatching { extApk.delete() }
        }
    }

    /**
     * Basic mode without the child: Android 12+ lets an app update itself silently when it holds "install unknown apps"
     * (setup grants it by appops) and is the package's installer of record (true after one update through our own
     * session; an adb / browser install is not). Anything else (older Android, HyperOS asking anyway) -> false, and
     * the caller falls back to the notification.
     */
    private fun installQuiet(ctx: Context, f: File): Boolean {
        if (Build.VERSION.SDK_INT < 31 || !ctx.packageManager.canRequestPackageInstalls()) return false
        var open = -1   // a session left behind by any failure below is abandoned (audit L26): a stale one blocks the next install
        val pi = ctx.packageManager.packageInstaller
        return runCatching {
            val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(ctx.packageName); setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = pi.createSession(p); open = id
            try { pi.openSession(id).use { s -> f.inputStream().use { i -> s.openWrite("kg", 0, f.length()).use { o -> i.copyTo(o); s.fsync(o) } } } }
            catch (e: Throwable) { runCatching { pi.abandonSession(id) }; throw e }
            status = "installing"
            // success replaces this process before we get here; "needs the child" comes back as err_user_action
            // someone is waiting on screen: an install that asks comes back at once; silence is not worth 90 s of "installing…"
            val res = pi.openSession(id).use { s -> Ts.commitAndWait(ctx, s, "dev.kidguard.SELF_UPDATE", if (wanted) 20 else 90) }
            // no answer in time: the install may still be running (big APK, slow dexopt): don't cancel it, it replaces us
            if (res == ctx.getString(R.string.err_timeout)) { Log.i(TAG, "quiet update still running after the wait"); return@runCatching true }
            if (res != null) {
                Log.i(TAG, "quiet update refused: $res"); runCatching { pi.abandonSession(id) }
                if (UpdateLogic.quietDenied(res)) prefs(ctx).edit().putString("quietNo", Build.FINGERPRINT).apply()
            }
            res == null
        }.getOrElse { Log.w(TAG, "quiet update", it); if (open >= 0) runCatching { pi.abandonSession(open) }; false }
    }

    /** Basic mode, from the child's tap: needs "install unknown apps" for KidGuard, then the system asks to confirm. */
    fun installInteractive(ctx: Context): Boolean {
        val f = apk(ctx); if (!f.exists()) return false
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return false
        }
        val app = ctx.applicationContext   // the thread must not hold the Activity
        // [wanted] stays: a confirm screen that got covered (Home, another app) opens again on the next MainActivity.onResume
        if (!uiStarting.compareAndSet(false, true)) return true   // a double onResume: one session
        prefs(app).edit().putString("from", current()).commit()
        Thread({
            runCatching {
                val (pi, id) = session(app, f)
                val old = uiSession; uiSession = id
                // only a session still open is ours to abandon (and its ABORTED to ignore); one the child closed already says ABORTED itself
                if (old >= 0 && pi.getSessionInfo(old) != null) { abandoned.add(old); runCatching { pi.abandonSession(old) } }
                pi.openSession(id).use { s ->
                    val pend = PendingIntent.getBroadcast(app, 7, Intent(ACTION).setClass(app, UpdateReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    s.commit(pend.intentSender)
                }
            }.onFailure { Log.e(TAG, "update install", it); status = "failed"; err = errText(app, it) }
            uiStarting.set(false)
        }, "update-ui").start()
        return true
    }

    /** Once, on the first screen of the new version: "Updated to vX" (null = nothing to say). */
    fun justUpdated(ctx: Context): String? {
        val p = prefs(ctx); val from = p.getString("from", "") ?: ""
        if (from.isEmpty() || from == current()) return null
        p.edit().remove("from").apply()
        Log.i(TAG, "updated from $from to ${current()}")
        return current()
    }

    fun failed(msg: String) { status = "failed"; err = msg.take(120) }

    /**
     * What the parent page shows for a failed run. Our own messages pass through; a raw platform exception
     * ("java.security.cert.CertPathValidatorException: Trust anchor…", Poco 2026-11-11) becomes a sentence a parent can act on.
     */
    private fun errText(ctx: Context, e: Throwable): String {
        val chain = generateSequence(e) { it.cause }.take(6).toList()
        return when {
            e is IllegalStateException && !e.message.isNullOrBlank() -> e.message!!.take(160)
            chain.any { it is javax.net.ssl.SSLException || it is java.security.GeneralSecurityException } -> ctx.getString(R.string.upd_err_tls)
            chain.any { it is java.io.IOException } -> ctx.getString(R.string.upd_err_net)
            else -> (e.javaClass.simpleName + ": " + (e.message ?: ctx.getString(R.string.err_generic))).take(160)
        }
    }

    /** Release / unpair: drop a waiting download and its notification. */
    fun forget(ctx: Context) {
        apk(ctx).delete(); File(ctx.filesDir, "update.part").delete()
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(8) }
    }
}

/** Status of the child-confirmed install: opens the system "Update this app?" screen. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        // an older session we abandoned for a new one says ABORTED: not the child's answer
        val sid = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (st != PackageInstaller.STATUS_SUCCESS && sid >= 0 && Update.abandoned.remove(sid)) return
        when (st) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // KidGuard on screen: it starts the confirm screen itself (always allowed). Else try from here and keep it
                // for the next MainActivity.onResume, in case Android blocked this background start.
                val show = Update.showConfirm
                if (show != null) show(confirm)
                else { Update.confirm = confirm; Update.confirmAt = System.currentTimeMillis(); runCatching { ctx.startActivity(confirm) } }
            }
            PackageInstaller.STATUS_SUCCESS -> Update.confirm = null
            PackageInstaller.STATUS_FAILURE_ABORTED -> { Update.confirm = null; Update.wanted = false }   // the child closed the confirm screen: still "ready", not an error
            else -> { Update.confirm = null; Update.wanted = false; Update.failed(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ctx.applicationContext.getString(R.string.upd_cancelled)) }
        }
    }
}
