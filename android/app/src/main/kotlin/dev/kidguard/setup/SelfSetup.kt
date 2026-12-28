package dev.kidguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random

/** adb key + certificate kept in app storage; the phone is "paired" with itself under this key. */
class SelfAdbManager(ctx: Context) : AbsAdbConnectionManager() {
    private val key: PrivateKey
    private val cert: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        val kf = File(ctx.filesDir, "adb_key.pk8"); val cf = File(ctx.filesDir, "adb_cert.der")
        var k: PrivateKey? = null; var c: Certificate? = null
        if (kf.exists() && cf.exists()) runCatching {
            k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
            c = cf.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        }
        if (k == null || c == null) {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            val alg = "SHA512withRSA"
            val name = X500Name("CN=KidGuard")
            val from = Date(); val to = Date(System.currentTimeMillis() + 365L * 86400_000)
            val ext = CertificateExtensions().apply { set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(kp.public).identifier)) }
            val info = X509CertInfo().apply {
                set("version", CertificateVersion(2))
                set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
                set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(alg)))
                set("subject", CertificateSubjectName(name))
                set("key", CertificateX509Key(kp.public))
                set("validity", CertificateValidity(from, to))
                set("issuer", CertificateIssuerName(name))
                set("extensions", ext)
            }
            val impl = X509CertImpl(info).apply { sign(kp.private, alg) }
            k = kp.private; c = impl
            kf.writeBytes(kp.private.encoded); cf.writeBytes(impl.encoded)
        }
        key = k!!; cert = c!!
    }

    override fun getPrivateKey(): PrivateKey = key
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "KidGuard"
}

/** Finds the local adbd's pairing / connect port through mDNS. [port] is 0 until seen. */
class AdbPortFinder(ctx: Context, private val type: String) {
    private val nsd = runCatching { ctx.applicationContext.getSystemService(NsdManager::class.java) }.getOrNull()
    @Volatile var port = 0
    private var service: String? = null
    private var active = false
    private val ui = Handler(Looper.getMainLooper())

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(t: String?, e: Int) { Log.w(TAG, "$type start failed $e"); active = false }
        override fun onStopDiscoveryFailed(t: String?, e: Int) {}
        override fun onDiscoveryStarted(t: String?) {}
        override fun onDiscoveryStopped(t: String?) {}
        override fun onServiceFound(s: NsdServiceInfo) { resolve(s, 0) }
        override fun onServiceLost(s: NsdServiceInfo) { if (s.serviceName == service) { port = 0; service = null } }
    }

    @Suppress("DEPRECATION")
    private fun resolve(s: NsdServiceInfo, tries: Int) {
        val mgr = nsd ?: return
        runCatching {
            mgr.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo?, e: Int) { if (active && tries < 5) ui.postDelayed({ resolve(s, tries + 1) }, 400) }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    // other phones on the Wi-Fi advertise too: only take the one on this device
                    if (isLocal(i.host)) { port = i.port; service = i.serviceName; Log.i(TAG, "$type -> ${i.host}:${i.port}") }
                }
            })
        }
    }

    fun start() { if (active) return; val mgr = nsd ?: return; active = true; runCatching { mgr.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { active = false; Log.w(TAG, "$type discover", it) } }
    fun stop() { if (!active) return; active = false; port = 0; runCatching { nsd?.stopServiceDiscovery(listener) } }

    private fun isLocal(a: InetAddress?): Boolean {
        if (a == null) return false
        if (a.isLoopbackAddress) return true
        return runCatching { NetworkInterface.getNetworkInterfaces().toList().any { n -> n.inetAddresses.toList().any { it.hostAddress == a.hostAddress } } }.getOrDefault(false)
    }

    companion object { const val TAG = "KidGuardSelf"; const val PAIRING = "_adb-tls-pairing._tcp"; const val CONNECT = "_adb-tls-connect._tcp" }
}

/** Pure helpers (unit tested). */
object SelfSetupLogic {
    /** ColorOS (Oppo/Realme/OnePlus) refuses adb permission grants until "Disable permission monitoring" is on. */
    fun permMonitoring(out: String) = Regex("UPDATE_APP_OPS_STATS|MANAGE_APP_OPS_MODES|GRANT_RUNTIME_PERMISSIONS|WRITE_SECURE_SETTINGS").containsMatchIn(out)

    /** Show the ColorOS "Disable permission monitoring" text only on ColorOS: MIUI prints GRANT_RUNTIME_PERMISSIONS / WRITE_SECURE_SETTINGS too (USB debugging (Security settings) off) and keeps its own hint. */
    fun permMonMessage(out: String, colorOs: Boolean) = colorOs && permMonitoring(out)

    /** The phone refuses shell commands it normally allows: "Calling identity is not authorized" (seen on `dpm
     *  set-active-admin`, 2026-11-19 owner report). Xiaomi / Redmi / POCO do this until "USB debugging (Security settings)" is on. */
    fun secBlocked(out: String) = "not authorized" in out.lowercase()

    /** Xiaomi "USB debugging (Security settings)" off: `getprop persist.security.adbinput` says "0" (2026-11-21, Redmi Note 13
     *  HyperOS 2: the run started before the switch was on, set-active-admin refused; the same command worked once it read 1).
     *  Empty = not MIUI / HyperOS, or a build without the property: don't guess, run as before. */
    fun xiaomiSecOff(prop: String) = prop.trim() == "0"

    /** A failed command's output for the screen / notification: first line only (no Java stack trace), at most 200 chars. */
    fun firstLine(out: String): String {
        val lines = out.trim().lineSequence().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("at ") }.toList()
        val head = lines.firstOrNull().orEmpty()
        // "Exception occurred while executing 'x':" says nothing alone: add the exception's own message
        val why = lines.drop(1).firstNotNullOfOrNull { Regex("""Exception: (.+)""").find(it)?.groupValues?.get(1) }
        return (if (why != null) "$head $why" else head).take(200)
    }

    /** String resource for a `dpm set-device-owner` refusal (second user / another owner / accounts / already set up), else null. */
    fun ownerFail(out: String): Int? {
        val o = out.lowercase()
        return when {
            "several users" in o || "already some users" in o || "other users" in o -> R.string.ss_do_users
            "already some accounts" in o || "accounts on the device" in o -> R.string.ss_do_accounts
            "device owner is already set" in o || "already has a device owner" in o || "already a device owner" in o -> R.string.ss_do_owner
            "provisioned" in o || "already been set up" in o || "set up already" in o -> R.string.ss_do_provisioned
            else -> null
        }
    }

    /** Refusals that basic mode does not mind (it needs no Device Owner): set up basic mode instead of stopping. */
    fun basicFallback(why: Int): Boolean = why == R.string.ss_do_users || why == R.string.ss_do_accounts || why == R.string.ss_do_owner || why == R.string.ss_do_provisioned

    private val ACCOUNT = Regex("""Account \{name=([^,}]*), type=([^}]*)\}""")

    /** Accounts listed by `dumpsys account` as "name (type)". */
    fun accounts(dump: String): List<String> = ACCOUNT.findAll(dump).map { "${it.groupValues[1]} (${it.groupValues[2]})" }.distinct().toList()

    /** One account of `dumpsys account`. */
    data class Acct(val name: String, val type: String) { val label get() = "$name ($type)" }

    private val AUTH = Regex("""AuthenticatorDescription \{type=([^}]*)\}, ComponentInfo\{([^/}]+)/""")

    /** Account type -> package of its authenticator (the RegisteredServicesCache section of `dumpsys account`). */
    fun authenticators(dump: String): Map<String, String> = AUTH.findAll(dump).associate { it.groupValues[1] to it.groupValues[2] }

    /** Package names of a `pm list packages` output ("package:a.b"). */
    fun packages(out: String): Set<String> = out.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() }.toSet()

    /**
     * What to do about the accounts: [disable] = authenticator packages to turn off for the Device Owner step (their
     * accounts then do not count; they come back when the app is enabled again), [keep] = the accounts that are kept,
     * [remove] = accounts of a system authenticator (Google, Xiaomi, Samsung, Oppo...: not safe to turn off), which the
     * parent must remove. An account whose authenticator is not listed is hidden already: ignored.
     */
    data class AccountPlan(val disable: List<String>, val keep: List<String>, val remove: List<String>)

    /** [thirdParty] = `pm list packages -3` (a preinstalled or updated system app is not in it, so it counts as system). */
    fun planAccounts(dump: String, thirdParty: Set<String>): AccountPlan {
        val auth = authenticators(dump)
        val disable = LinkedHashSet<String>(); val keep = ArrayList<String>(); val remove = ArrayList<String>()
        for (a in ACCOUNT.findAll(dump).map { Acct(it.groupValues[1], it.groupValues[2]) }.distinct()) {
            val pkg = auth[a.type] ?: continue
            if (pkg in thirdParty && PKG_OK.matches(pkg)) { disable += pkg; keep += a.label } else remove += a.label
        }
        return AccountPlan(disable.toList(), keep, remove)
    }

    private val PKG_OK = Regex("[A-Za-z0-9_.]+")   // goes into a shell line

    /** Restart in progress (Store.ownerPending): when it started, whether to turn Wireless debugging off at the end, and the packages turned off. */
    data class Pending(val at: Long, val wifiOff: Boolean, val pkgs: List<String>)
    const val PENDING_MAX_MS = 10 * 60_000L
    fun encodePending(p: Pending) = "${p.at}|${if (p.wifiOff) 1 else 0}|${p.pkgs.joinToString(",")}"
    fun decodePending(s: String): Pending? {
        val f = s.split('|'); if (f.size != 3) return null
        val at = f[0].toLongOrNull() ?: return null
        return Pending(at, f[1] == "1", f[2].split(',').filter { PKG_OK.matches(it) })
    }
    /** Too old to go on with set-device-owner: only turn the apps back on. */
    fun pendingStale(p: Pending, now: Long) = now - p.at > PENDING_MAX_MS || now < p.at

    /** New value for enabled_accessibility_services, or null if our entry is already there. */
    fun withAccessibility(current: String, entry: String): String? {
        val cur = current.trim().let { if (it == "null") "" else it }
        if (cur.split(':').contains(entry)) return null
        return if (cur.isEmpty()) entry else "$cur:$entry"
    }

    fun ok(out: String) = !Regex("Error|Exception|denied|Failure", RegexOption.IGNORE_CASE).containsMatchIn(out)
}

/**
 * The self-setup job. Lives in the process (not the activity) so it keeps going while the user is in Settings and the
 * code arrives through a notification reply.
 */
object SelfSetup {
    const val PKG = "dev.kidguard"
    const val ACC = "$PKG/$PKG.Acc"
    const val STEP_TODO = 0; const val STEP_RUN = 1; const val STEP_OK = 2; const val STEP_ERR = 3
    /** Step labels (string resources), in order. */
    val STEPS = intArrayOf(
        R.string.step_pair, R.string.step_accounts, R.string.step_owner,
        R.string.step_usage, R.string.step_secure, R.string.step_acc, R.string.step_battery,
    )
    private const val CH = "selfsetup"; private const val NID = 41; const val KEY_CODE = "code"; const val ACTION_CODE = "dev.kidguard.PAIR_CODE"

    val state = IntArray(STEPS.size)
    @Volatile var message = ""          // last error / final line
    /** What to show for a failed command: a known block in words (Xiaomi security debugging), else its first line. */
    private fun failText(app: android.content.Context, out: String): String = when {
        SelfSetupLogic.secBlocked(out) -> app.getString(R.string.ss_sec_debug)
        else -> SelfSetupLogic.firstLine(out).ifBlank { app.getString(R.string.ss_cmd_fail) }
    }
    @Volatile var running = false
    /** ColorOS: the run waits for "Disable permission monitoring" ([PermMon]); [permMonOk] = the adb probe passed. */
    @Volatile var permMonWait = false
    @Volatile var permMonOk = false
    private val wake = Object()
    /** SelfSetupActivity came back (maybe from Developer options): probe again now instead of in up to 3 s. */
    fun recheck() { synchronized(wake) { wake.notifyAll() } }
    @Volatile var done = false
    @Volatile var turnOffWifi = true
    @Volatile var wifiOff: Boolean? = null  // result of the optional last step
    @Volatile var pairOnly = false      // set by SelfAdb.pair: pair + connect, none of the Device Owner steps
    /** The parent chose basic mode (keeps every account, owner 2026-11-18): no account check, no Device Owner, same grants. */
    @Volatile var wantBasic = false
    /** Device Owner was refused (phone accounts, other users, another owner): this run set up basic mode instead. */
    @Volatile var basic = false
    private var basicWhy = ""
    private var pairing: AdbPortFinder? = null
    private var connecting: AdbPortFinder? = null

    val pairingPort get() = pairing?.port ?: 0
    val connectPort get() = connecting?.port ?: 0

    fun startDiscovery(ctx: Context) {
        if (pairing == null) pairing = AdbPortFinder(ctx, AdbPortFinder.PAIRING)
        if (connecting == null) connecting = AdbPortFinder(ctx, AdbPortFinder.CONNECT)
        pairing!!.start(); connecting!!.start()
    }

    fun stopDiscovery() { pairing?.stop(); connecting?.stop() }

    /** Starts the job on a background thread: pair with [code], connect, run every step. Port 0 = use the discovered one. */
    fun start(ctx: Context, code: String, pairPort: Int = 0, connPort: Int = 0, pairOnly: Boolean = false) {
        val app = ctx.applicationContext
        synchronized(this) { if (running || resuming) return; running = true; done = false; message = ""; wifiOff = null; permMonWait = false; basic = wantBasic; state.fill(STEP_TODO) }
        if (wantBasic) basicWhy = app.getString(R.string.ss_basic_chosen)
        startDiscovery(app)
        Thread({ runCatching { job(app, code.trim(), pairPort, connPort, pairOnly) }.onFailure { Log.w(AdbPortFinder.TAG, "job", it); fail(app, it.message ?: it.toString()) }; this.pairOnly = false; wantBasic = false; running = false }, "selfsetup").start()
    }

    private fun mark(app: Context, i: Int, s: Int) { state[i] = s; notifyProgress(app, if (s == STEP_RUN) app.getString(STEPS[i]) + "..." else null) }

    private fun fail(app: Context, msg: String) {
        Log.w(AdbPortFinder.TAG, "failed: $msg")
        permMonWait = false
        val i = state.indexOf(STEP_RUN); if (i >= 0) state[i] = STEP_ERR
        message = msg; notifyFinal(app, app.getString(R.string.ss_failed, msg))
        SelfAdb.drop()   // a half-open link would make the next run's connect() fail with no reason
    }

    private fun waitFor(ms: Long, get: () -> Int): Int { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { val v = get(); if (v > 0) return v; Thread.sleep(200) }; return 0 }

    private fun job(app: Context, code: String, pairPort: Int, connPort: Int, onlyPair: Boolean) {
        val m = SelfAdb.manager(app)
        runCatching { m.setTimeout(10, java.util.concurrent.TimeUnit.SECONDS) }   // a hung connect must not keep [running] (and SelfAdb) blocked
        // 1) pair, then connect
        mark(app, 0, STEP_RUN)
        // the shared manager may still hold an old link (5555, an old Wireless debugging port): libadb's connect() then
        // returns false with no reason ("Không kết nối được tới chính máy này:" with nothing after it, owner 2026-11-18)
        if (runCatching { m.isConnected }.getOrDefault(false)) { Log.i(AdbPortFinder.TAG, "dropping the old adb link"); SelfAdb.drop() }
        val pp = if (pairPort > 0) pairPort else waitFor(8000) { pairingPort }
        if (pp == 0) return fail(app, app.getString(R.string.ss_no_pair_port))
        val paired = runCatching { m.pair("127.0.0.1", pp, code) }
        if (paired.isFailure || paired.getOrNull() != true) return fail(app, app.getString(R.string.ss_pair_fail) + " " + (paired.exceptionOrNull()?.message ?: ""))
        val cp = if (connPort > 0) connPort else waitFor(12000) { connectPort }
        if (cp == 0) return fail(app, app.getString(R.string.ss_no_conn_port))
        Log.i(AdbPortFinder.TAG, "paired, connecting to $cp")
        val c = runCatching { m.connect("127.0.0.1", cp) }
        Log.i(AdbPortFinder.TAG, "connect -> $c")
        if (c.isFailure || c.getOrNull() != true) return fail(app, app.getString(R.string.ss_conn_fail, c.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: app.getString(R.string.ss_conn_refused)))
        state[0] = STEP_OK
        if (onlyPair) {   // SelfAdb.pair: the key is paired, the shell works while Wireless debugging stays on
            runCatching { m.disconnect() }
            SelfAdb.invalidate(); stopDiscovery()
            done = true; message = app.getString(R.string.ss_paired)
            notifyFinal(app, message); Guard.start(app); return
        }

        fun sh(cmd: String): String {
            Log.i(AdbPortFinder.TAG, "sh: $cmd")
            val s = m.openStream("shell:$cmd")
            Log.i(AdbPortFinder.TAG, "stream open")
            // the library throws "Stream closed" at the end of the output instead of returning -1
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            Thread { runCatching { Thread.sleep(25000) }; if (!finished.get()) runCatching { s.close() } }.apply { isDaemon = true }.start()   // never hang forever
            val input = s.openInputStream(); val bo = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
            try { while (true) { val n = input.read(buf); if (n < 0) break; bo.write(buf, 0, n) } } catch (_: java.io.IOException) { }
            finished.set(true); runCatching { s.close() }
            return bo.toString("UTF-8").trim()
        }
        // steps 3-6 (usage, secure settings, accessibility, battery) do not depend on each other: a failure is kept and the
        // rest still run (owner 2026-11-20: ColorOS stopped at usage access and left battery undone); one failure notice at the end
        val soft = mutableListOf<String>()
        fun step(i: Int, cmd: String, need: ((String) -> Boolean)? = null, keepGoing: Boolean = false): Boolean {
            mark(app, i, STEP_RUN)
            val out = sh(cmd); Log.i(AdbPortFinder.TAG, "$cmd -> $out")
            val good = if (need != null) need(out) else SelfSetupLogic.ok(out)
            if (!good) { state[i] = STEP_ERR; message = failText(app, out)
                // `dpm set-device-owner` refusals come with a raw Java exception: say what to do instead (the raw text stays in logcat)
                if (i == 2) SelfSetupLogic.ownerFail(out)?.let { message = app.getString(it) }
                if (SelfSetupLogic.permMonMessage(out, PermMon.colorOs())) message = app.getString(R.string.ss_perm_mon)
                if (keepGoing) { if (message !in soft) soft += message; return false }
                notifyFinal(app, app.getString(R.string.ss_failed, message)); runCatching { m.disconnect() }; return false }   // every failed step lets the adb link go
            state[i] = STEP_OK; return true
        }

        // ColorOS: "Disable permission monitoring" off = every grant below fails (owner 2026-11-20, new Oppo: stopped at usage
        // access). Probe with the usage-access grant itself (step 3 does it again); blocked -> open the page and wait here
        // with the link up (no re-pairing) until it passes: polled every 3 s, at once when SelfSetupActivity comes back.
        val colorOs = runCatching { sh("getprop ro.build.version.opporom; getprop ro.build.version.oplusrom") }.getOrDefault("").isNotBlank() || PermMon.colorOs()
        if (colorOs) {
            var probe = PermMonLogic.probe(sh("appops set $PKG GET_USAGE_STATS allow"))
            Log.i(AdbPortFinder.TAG, "permission monitoring probe -> $probe (hint ${PermMon.hintOn()})")
            if (probe == PermMonLogic.Probe.BLOCKED) {
                permMonWait = true; message = app.getString(R.string.ssa_pm_wait); notifyProgress(app, message)
                android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { PermMon.open(app) } }
                val end = System.currentTimeMillis() + 10 * 60_000L
                while (probe == PermMonLogic.Probe.BLOCKED && System.currentTimeMillis() < end) {
                    synchronized(wake) { wake.wait(3000) }
                    probe = PermMonLogic.probe(sh("appops set $PKG GET_USAGE_STATS allow"))
                }
                permMonWait = false
                if (probe == PermMonLogic.Probe.BLOCKED) {
                    message = app.getString(R.string.ss_perm_mon)
                    notifyFinal(app, app.getString(R.string.ss_failed, message)); runCatching { m.disconnect() }; return
                }
                message = ""
            }
            if (probe == PermMonLogic.Probe.OK) permMonOk = true
        }

        // 2) accounts: app accounts (Zalo, Facebook...) are kept: their apps are turned off, the phone restarts once (Android
        // caches the account check until boot), the steps go on in [resume] and the apps are turned back on. Phone accounts must go.
        mark(app, 1, STEP_RUN)
        val dump = sh("dumpsys account")
        if (!wantBasic && SelfSetupLogic.accounts(dump).isNotEmpty() && !Policy.isOwner(app)) {
            val plan = SelfSetupLogic.planAccounts(dump, SelfSetupLogic.packages(sh("pm list packages -3")))
            // phone accounts (Google, Xiaomi...) block Device Owner: set up basic mode now instead of stopping (owner
            // 2026-11-18 "cài nhanh mà vẫn dùng được chế độ cơ bản"); removing them and running again upgrades to Device Owner
            if (plan.remove.isNotEmpty()) { basic = true; basicWhy = app.getString(R.string.ss_basic_accounts, plan.remove.joinToString(", ")) }
            else if (plan.disable.isNotEmpty()) { restartForAccounts(app, plan.disable, ::sh); return }
        }
        state[1] = STEP_OK
        // Xiaomi: the shell can't add an admin or grant until "USB debugging (Security settings)" is on: say so before any step
        if (SelfSetupLogic.xiaomiSecOff(runCatching { sh("getprop persist.security.adbinput") }.getOrDefault(""))) {
            state[2] = STEP_ERR; message = app.getString(R.string.ss_sec_debug)
            notifyFinal(app, app.getString(R.string.ss_failed, message)); runCatching { m.disconnect() }; return
        }
        // Android 13+ "restricted settings": an APK installed from a browser / file manager may not get device admin or accessibility, even over adb (2026-11-19, set-active-admin -> "Calling identity is not authorized"). adb can lift it; harmless elsewhere.
        runCatching { Log.i(AdbPortFinder.TAG, "restricted settings -> " + sh("appops set $PKG ACCESS_RESTRICTED_SETTINGS allow")) }
        // 3..7 (same as setup.sh, minus install)
        // a rerun after a partly failed setup: we already are Device Owner ("already set" would stop it here), so go on
        if (Policy.isOwner(app)) { Log.i(AdbPortFinder.TAG, "already Device Owner: skip set-device-owner"); state[2] = STEP_OK }
        else if (!basic) {
            mark(app, 2, STEP_RUN)
            val out = sh("dpm set-device-owner $PKG/.Admin"); Log.i(AdbPortFinder.TAG, "set-device-owner -> $out")
            if (!out.contains("Success")) {
                // a known refusal (users / accounts / another owner / set up already): basic mode; anything else stops as before
                val why = SelfSetupLogic.ownerFail(out)
                if (why == null || !SelfSetupLogic.basicFallback(why)) {
                    state[2] = STEP_ERR; message = why?.let { app.getString(it) } ?: failText(app, out)
                    if (SelfSetupLogic.permMonMessage(out, PermMon.colorOs())) message = app.getString(R.string.ss_perm_mon)
                    notifyFinal(app, app.getString(R.string.ss_failed, message)); runCatching { m.disconnect() }; return
                }
                basic = true; basicWhy = app.getString(why)
            } else state[2] = STEP_OK
        }
        // basic mode: device admin instead of Device Owner (the rest of the steps are the same)
        // a refused set-device-owner leaves our admin "being removed" for a moment (measured, Android 13): wait it out
        if (basic) {
            mark(app, 2, STEP_RUN)
            var out = ""
            for (t in 0 until 10) { out = sh("dpm set-active-admin --user current $PKG/.Admin"); if ("being removed" !in out) break; Thread.sleep(1000) }
            Log.i(AdbPortFinder.TAG, "set-active-admin -> $out")
            if (!out.contains("Success") && !Basic.adminActive(app) && SelfSetupLogic.secBlocked(out)) {
                // Xiaomi HyperOS (2026-11-19, again 2026-11-21 with "USB debugging (Security settings)" ON): the shell may not
                // add an admin. Don't stop: the other steps often still work, and the admin is one tap in the checklist.
                // The diag line (security switch property, owners) is what the next report needs to find the real cause.
                val diag = runCatching { "adbinput=" + sh("getprop persist.security.adbinput").trim() + " owners=" + SelfSetupLogic.firstLine(sh("dpm list-owners")) }.getOrDefault("")
                Log.i(AdbPortFinder.TAG, "admin blocked: $diag")
                state[2] = STEP_ERR; soft += app.getString(R.string.ss_admin_manual) + if (diag.isNotEmpty()) " ($diag)" else ""
            } else if (!out.contains("Success") && !Basic.adminActive(app)) {
                // why basic mode was tried (another Device Owner, accounts...) + why it failed: both lines, not just the last
                state[2] = STEP_ERR; message = listOfNotNull(basicWhy.takeIf { it.isNotBlank() && !wantBasic }, failText(app, out)).joinToString("\n")
                notifyFinal(app, app.getString(R.string.ss_failed, message)); runCatching { m.disconnect() }; return
            } else state[2] = STEP_OK
        }
        step(3, "appops set $PKG GET_USAGE_STATS allow", keepGoing = true)
        step(4, "pm grant $PKG android.permission.WRITE_SECURE_SETTINGS", keepGoing = true)
        optionalGrants(::sh)
        mark(app, 5, STEP_RUN)
        val accErr = enableAccessibility(::sh)
        if (accErr != null) {
            state[5] = STEP_ERR; val why = if (SelfSetupLogic.permMonMessage(accErr, PermMon.colorOs())) app.getString(R.string.ss_perm_mon) else accErr.ifBlank { app.getString(R.string.ss_cmd_fail) }
            if (why !in soft) soft += why
        } else state[5] = STEP_OK
        step(6, "dumpsys deviceidle whitelist +$PKG", { !it.contains("Unknown", true) && !it.contains("Exception", true) }, keepGoing = true)
        // basic mode: what Device Owner would grant itself (location incl. background, notifications...) is granted here,
        // the same list AutoGrant runs later; errors ignored (the checklist still shows what is left)
        if (basic) for (c in runCatching { AutoGrant.missing(app) }.getOrDefault(emptyList())) runCatching { Log.i(AdbPortFinder.TAG, "autogrant: $c -> " + sh(c)) }
        else if (!Flavor.HOME) for (c in runCatching { AutoGrant.castGrant(app) }.getOrDefault(emptyList())) runCatching { Log.i(AdbPortFinder.TAG, "castgrant: $c -> " + sh(c)) }
        if (soft.isNotEmpty()) {
            message = soft.joinToString("\n"); stopDiscovery()
            notifyFinal(app, app.getString(R.string.ss_failed, message)); runCatching { m.disconnect() }; Guard.start(app); return
        }
        // ColorOS: a Recents swipe is a real force-stop (alarms gone, Accessibility turned off): lock-card hint ([colorOs] read above)
        // optional: Wireless debugging off. The link drops with it, so no reading afterwards.
        if (turnOffWifi) { runCatching { sh("settings put global adb_wifi_enabled 0") }; wifiOff = true }
        runCatching { m.disconnect() }; SelfAdb.invalidate()
        done = true; message = if (basic) app.getString(R.string.ss_done_basic, basicWhy) else app.getString(R.string.ss_done)
        if (colorOs) message += "\n" + app.getString(R.string.ss_coloros)
        stopDiscovery()
        notifyFinal(app, message)
        Guard.start(app)
    }

    /** Optional grants (errors ignored): remote phone settings, Do Not Disturb, notification dots, bank-app reopen, silent updates, fast screen cast. */
    private fun optionalGrants(sh: (String) -> String) {
        runCatching { sh("appops set $PKG WRITE_SETTINGS allow") }; runCatching { sh("cmd notification allow_dnd $PKG") }
        runCatching { sh("cmd notification allow_listener $PKG/$PKG.NotifDots") }   // launcher notification dots
        runCatching { sh("appops set $PKG SYSTEM_ALERT_WINDOW allow") }   // bank app reopen (basic mode)
        runCatching { sh("pm grant $PKG android.permission.RECORD_AUDIO"); sh("appops set $PKG RECORD_AUDIO allow") }   // "listen" after an SOS: never ask the child then
        if (!Flavor.HOME) runCatching { sh("pm grant $PKG android.permission.READ_CALL_LOG"); sh("pm grant $PKG android.permission.READ_CONTACTS") }   // Calls card: recent calls + unknown caller
        runCatching { sh("appops set $PKG REQUEST_INSTALL_PACKAGES allow") }   // self-update without asking (basic mode)
        // fast cast auto-setup bundle (AutoGrant.castGrant): PROJECT_MEDIA package + uid, casting notice permission, background allowed
        runCatching { sh("appops set $PKG PROJECT_MEDIA allow") }
        runCatching { sh("appops set --uid $PKG PROJECT_MEDIA allow") }
        runCatching { sh("pm grant $PKG android.permission.POST_NOTIFICATIONS") }
        runCatching { sh("cmd appops set $PKG RUN_ANY_IN_BACKGROUND allow") }
    }

    /** Adds our service to enabled_accessibility_services and turns accessibility on. Returns the error text, or null when both writes went through. */
    private fun enableAccessibility(sh: (String) -> String): String? {
        val merged = SelfSetupLogic.withAccessibility(sh("settings get secure enabled_accessibility_services"), ACC)
        if (merged != null) {
            // single-quoted for the phone's shell: refuse a value that could break out of the quotes (same as setup.sh)
            if (merged.contains('\'')) return merged
            val r = sh("settings put secure enabled_accessibility_services '$merged'")
            if (!SelfSetupLogic.ok(r)) return r
        }
        val r = sh("settings put secure accessibility_enabled 1")
        return if (SelfSetupLogic.ok(r)) null else r
    }

    // ---- keep the child's app accounts: turn their apps off, restart once, set Device Owner, turn them on ----

    /** Turns [pkgs] off (their accounts stop counting), remembers it in Store, restarts the phone. [resume] goes on after the boot. */
    private fun restartForAccounts(app: Context, pkgs: List<String>, sh: (String) -> String) {
        val store = Store.of(app)
        fun undo() { pkgs.forEach { runCatching { sh("pm enable $it") } }; store.ownerPending = "" }
        // Wireless debugging has to come back by itself after the restart: needs this permission
        val grant = sh("pm grant $PKG android.permission.WRITE_SECURE_SETTINGS")
        if (!SelfSetupLogic.ok(grant)) {
            // ColorOS without "Disable permission monitoring" fails here first on a phone with app accounts: same hint as step 4
            state[1] = STEP_ERR; message = failText(app, grant)
            if (SelfSetupLogic.permMonMessage(grant, PermMon.colorOs())) message = app.getString(R.string.ss_perm_mon)
            notifyFinal(app, app.getString(R.string.ss_failed, message)); return
        }
        store.ownerPending = SelfSetupLogic.encodePending(SelfSetupLogic.Pending(System.currentTimeMillis(), turnOffWifi, pkgs))   // before the first disable: a crash in between still turns them on
        for (p in pkgs) {
            // the link dropping here throws: the apps already turned off come back now, not at the next boot / Guard start
            // (the note of what is off is dropped only when every app really came back; else [resume] still does it)
            val out = try { sh("pm disable-user --user 0 $p") } catch (e: Exception) {
                if (pkgs.all { q -> runCatching { sh("pm enable $q") }.isSuccess }) store.ownerPending = ""
                throw e
            }
            if (!out.contains("disabled")) {
                undo(); state[1] = STEP_ERR; message = failText(app, out)
                notifyFinal(app, app.getString(R.string.ss_failed, message)); return
            }
        }
        Thread.sleep(14_000); sh("sync")   // Android writes the app state to disk ~10 s later: rebooting sooner loses it
        state[1] = STEP_OK
        message = app.getString(R.string.ss_restart, pkgs.joinToString(", "))
        notifyFinal(app, message)
        Log.i(AdbPortFinder.TAG, "restart for accounts, apps off: $pkgs")
        runCatching { sh("reboot") }
    }

    @Volatile private var resuming = false

    /**
     * After the restart (BOOT_COMPLETED) and on every app start: finish what [restartForAccounts] began, and in every case
     * turn the apps back on. Runs in the background; does nothing when no restart is pending.
     */
    fun resume(ctx: Context) {
        val app = ctx.applicationContext
        val store = Store.of(app)
        val raw = store.ownerPending
        if (raw.isEmpty()) return
        val pend = SelfSetupLogic.decodePending(raw) ?: run { store.ownerPending = ""; return }
        synchronized(this) { if (resuming || running) return; resuming = true }
        Thread({
            try { resumeJob(app, store, pend) }
            catch (e: Throwable) { Log.w(AdbPortFinder.TAG, "resume", e); runCatching { finishApps(app, store, pend, e.message ?: e.toString()) } }
            finally { resuming = false }
        }, "selfsetup-resume").start()
    }

    private fun resumeJob(app: Context, store: Store, pend: SelfSetupLogic.Pending) {
        // null = no shell (Wireless debugging dropped): that is a failure, never an empty "ok" answer
        var lost = false
        fun sh(cmd: String): String = SelfAdb.run(app, cmd) ?: run { lost = true; "" }
        var err: String? = null
        var basicWhyR: String? = null   // Device Owner refused after the restart for a known reason: basic mode, like the first run (review 2026-11-18)
        if (!Policy.isOwner(app)) {
            val start = System.currentTimeMillis()
            if (SelfSetupLogic.pendingStale(pend, start)) err = app.getString(R.string.ss_resume_late)
            else {
                notifyProgress(app, app.getString(R.string.ss_resume_run))
                val deadline = minOf(pend.at + SelfSetupLogic.PENDING_MAX_MS, start + 4 * 60_000L)   // Wi-Fi and Wireless debugging come up some time after boot
                var out: String? = null
                while (System.currentTimeMillis() < deadline) {
                    SelfAdb.invalidate(); out = SelfAdb.run(app, "dpm set-device-owner $PKG/.Admin")
                    // null = no shell yet; "accounts" = Android re-checks them in the background for ~30 s after boot (measured)
                    if (out != null && !out.contains("accounts", true)) break
                    Thread.sleep(8000)
                }
                err = when {
                    Policy.isOwner(app) -> null
                    out == null -> app.getString(R.string.ss_resume_noadb)
                    // the same sentence as the first run for a known refusal (several users, already provisioned...), not the raw dpm text
                    else -> SelfSetupLogic.ownerFail(out)?.let { app.getString(it) } ?: failText(app, out)
                }
                val why = if (err != null && out != null) SelfSetupLogic.ownerFail(out) else null
                if (why != null && SelfSetupLogic.basicFallback(why)) {
                    var a = ""
                    runCatching { sh("appops set $PKG ACCESS_RESTRICTED_SETTINGS allow") }
                    for (t in 0 until 10) { a = sh("dpm set-active-admin --user current $PKG/.Admin"); if ("being removed" !in a) break; Thread.sleep(1000) }
                    Log.i(AdbPortFinder.TAG, "resume set-active-admin -> $a")
                    if (a.contains("Success") || Basic.adminActive(app)) { err = null; basicWhyR = app.getString(why) }
                }
            }
        }
        if (err == null) {
            val r1 = sh("appops set $PKG GET_USAGE_STATS allow"); val r2 = sh("pm grant $PKG android.permission.WRITE_SECURE_SETTINGS")
            if (lost) err = app.getString(R.string.ss_conn_lost)
            else if (!SelfSetupLogic.ok(r1)) err = r1 else if (!SelfSetupLogic.ok(r2)) err = r2
            else {
                optionalGrants(::sh); err = enableAccessibility(::sh)
                if (err == null) { val r3 = sh("dumpsys deviceidle whitelist +$PKG"); if (!SelfSetupLogic.ok(r3)) err = r3 }
                if (lost) err = app.getString(R.string.ss_conn_lost)
            }
        }
        finishApps(app, store, pend, err, basicWhyR)
    }

    /** Always: apps back on. Then tell the parent how it went. [err] = why the steps did not finish, or null. */
    private fun finishApps(app: Context, store: Store, pend: SelfSetupLogic.Pending, err: String?, basicWhy: String? = null) {
        val left = enableApps(app, pend.pkgs)
        if (left.isEmpty()) store.ownerPending = ""   // else it stays: the next boot / app start tries again
        if (err == null && pend.wifiOff) runCatching { android.provider.Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0) }
        val text = buildString {
            if (err == null) append(if (basicWhy != null) app.getString(R.string.ss_done_basic, basicWhy) else app.getString(R.string.ss_done)) else append(app.getString(R.string.ss_failed, err))
            if (left.isEmpty()) append("\n").append(app.getString(R.string.ss_apps_back, pend.pkgs.joinToString(", ")))
            else append("\n").append(app.getString(R.string.ss_apps_off, left.joinToString(", ")))
        }
        message = text; done = err == null && left.isEmpty()
        notifyFinal(app, text)
        Guard.start(app)
    }

    /** `pm enable` each; returns the ones still off (empty = all back). Without a shell nothing can be turned on: they stay in the list. */
    private fun enableApps(app: Context, pkgs: List<String>): List<String> {
        var left = pkgs
        repeat(3) {
            for (p in left) SelfAdb.run(app, "pm enable $p")
            val off = SelfAdb.run(app, "pm list packages -d")?.let { SelfSetupLogic.packages(it) }
            if (off != null) left = left.filter { it in off }
            if (left.isEmpty()) return left
            SelfAdb.invalidate(); Thread.sleep(3000)
        }
        return left
    }

    // ---- notification with a reply box: the pairing dialog closes if the user leaves Settings, so the code is typed here ----
    private fun nm(ctx: Context): NotificationManager {
        val n = ctx.getSystemService(NotificationManager::class.java)
        n.createNotificationChannel(NotificationChannel(CH, ctx.getString(R.string.ch_selfsetup), NotificationManager.IMPORTANCE_HIGH))
        return n
    }

    private fun base(ctx: Context) = Notification.Builder(ctx, CH).setSmallIcon(R.drawable.ic_key).setOnlyAlertOnce(true)

    /** Shows "Nhập mã ghép" with an inline reply field. Guarded so a blocked/restricted notification never crashes setup. */
    fun askCodeNotification(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching {
            val pi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, PairCodeReceiver::class.java).setAction(ACTION_CODE).setPackage(ctx.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val ri = RemoteInput.Builder(KEY_CODE).setLabel(ctx.getString(R.string.ss_code_label)).build()
            val act = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_key), ctx.getString(R.string.ss_code_action), pi).addRemoteInput(ri).build()
            nm(ctx).notify(NID, base(ctx).setContentTitle(ctx.getString(R.string.ss_code_title))
                .setContentText(ctx.getString(R.string.ss_code_text))
                .setAutoCancel(false).setOngoing(true).addAction(act).build())
        }.onFailure { Log.w(AdbPortFinder.TAG, "code notification", it) }
    }

    private fun notifyProgress(ctx: Context, text: String?) {
        if (text == null) return
        runCatching { nm(ctx).notify(NID, base(ctx).setContentTitle(ctx.getString(R.string.ss_running)).setContentText(text).setOngoing(true).build()) }
    }

    private fun notifyFinal(ctx: Context, text: String) {
        runCatching { nm(ctx).notify(NID, base(ctx).setContentTitle("KidGuard").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).build()) }
    }

    fun cancelNotification(ctx: Context) { runCatching { nm(ctx).cancel(NID) } }
}

/** Receives the 6-digit code typed in the notification and starts the job. */
class PairCodeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(SelfSetup.KEY_CODE)?.toString()?.filter { it.isDigit() } ?: return
        if (code.length != 6) {
            SelfSetup.message = ctx.applicationContext.getString(R.string.ss_code_6); SelfSetup.askCodeNotification(ctx.applicationContext); return
        }
        SelfSetup.start(ctx, code, pairOnly = SelfSetup.pairOnly)
    }
}
