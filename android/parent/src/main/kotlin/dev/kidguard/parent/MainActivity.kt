package dev.kidguard.parent

import dev.kidguard.Langs
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/** JS bridge `window.KGApp`. Only the page served from our own 127.0.0.1 origin is ever loaded in the WebView. */
class Bridge(private val a: MainActivity) {
    private fun subGate(): Boolean {
        if (!Sub.isLocked(a.applicationContext)) return false
        a.runOnUiThread { a.openSubDialog() }
        return true
    }
    @JavascriptInterface fun subLocked(): String = Sub.isLocked(a.applicationContext).toString()
    @JavascriptInterface fun subInfo(): String = Sub.infoJson(a.applicationContext)
    @JavascriptInterface fun subSetAccount(user: String) { Sub.setAccount(a.applicationContext, user) }
    @JavascriptInterface fun subShow() { a.runOnUiThread { a.openSubDialog(false) } }
    @JavascriptInterface fun subManage() { a.runOnUiThread { a.openSubDialog(true) } }
    @JavascriptInterface fun version() = "1"
    /** "true": this app picks files (file chooser) and saves downloads (blob / data / same-origin) to Downloads. */
    @JavascriptInterface fun files() = "true"
    // blob download: the page's JS (see MainActivity.onDownloadStart) hands the bytes over in chunks
    @JavascriptInterface fun dlBegin(name: String, mime: String): String = if (subGate()) "" else Downloads.begin(a, name, mime)
    @JavascriptInterface fun dlChunk(id: String, b64: String): Boolean = !Sub.isLocked(a.applicationContext) && Downloads.chunk(id, b64)
    @JavascriptInterface fun dlEnd(id: String, ok: String) { if (subGate()) return; Downloads.end(a, id, ok == "true") }
    /** The kid list survives a proxy port change (localStorage is per origin). */
    @JavascriptInterface fun getKids(): String = Store.kids(a)
    @JavascriptInterface fun setKids(json: String) {
        if (subGate()) return
        if (json.length > 100_000) return
        val old = Logic.parseKids(Store.kids(a))
        Store.setKids(a, org.json.JSONArray(json).toString())   // throws (ignored by WebView) on invalid JSON
        val nowKids = Logic.parseKids(Store.kids(a)); val now = nowKids.map { it.key }.toSet()
        val routes = nowKids.mapNotNull { Logic.pushRoute(it) }.toSet()
        // removed kids AND kids whose relay route changed / went away (a LAN kid's relay creds): the old relay stops pushing
        Push.sync(a.applicationContext, old.filter { it.key !in now || Logic.pushRoute(it).let { r -> r != null && r !in routes } })
        // the permission is asked when the first kid is added (not cold at launch: the parent sees why)
        if (old.isEmpty() && now.isNotEmpty() && Store.notify(a)) askNotif()
    }
    /**
     * Asks for the notification permission once; when it was already asked (Android 13 shows no second dialog) or it is
     * granted but the app's notifications are off, opens the system page. Returns "ok" | "asked" | "settings".
     */
    @JavascriptInterface fun askNotif(): String {
        if (subGate()) return "sub"
        if (CheckJob.canNotify(a.applicationContext)) return "ok"
        val needPerm = Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needPerm && !Store.notifAsked(a)) {
            Store.setNotifAsked(a)
            a.runOnUiThread { a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
            return "asked"
        }
        openNotifSettings()
        return "settings"
    }
    /**
     * "Do alerts arrive?" card. JSON: {enabled (app switch), perm (OS allows notifications), lastCheck (ms of the last background
     * check, 0 = never), push ("off" no FCM in this build | "none" no relay kid | "wait" | "ok" | "part" | "fail"), pushAt (ms), pushBad (kid names), battery
     * (true = this app is exempt from battery optimisation), sdk}.
     */
    @JavascriptInterface fun notifHealth(): String {
        val c = a.applicationContext
        val pm = c.getSystemService(android.os.PowerManager::class.java)
        return org.json.JSONObject().put("enabled", Store.notify(a)).put("perm", CheckJob.canNotify(c)).put("lastCheck", Store.checkAt(a))
            .put("push", Push.status(c)).put("pushAt", Store.pushAt(a)).put("pushBad", Store.pushBad(a)).put("battery", pm?.isIgnoringBatteryOptimizations(c.packageName) == true)
            .put("sdk", Build.VERSION.SDK_INT).toString()
    }
    /** Posts a test notification: "ok" | "blocked" (permission or the app's notifications are off). */
    @JavascriptInterface fun sendTest(): String = if (subGate()) "sub" else if (Notif.test(a.applicationContext)) "ok" else "blocked"
    /** The system's one-tap "let KidGuard run in the background" dialog; the full battery page when that is refused. */
    @JavascriptInterface fun openBatterySettings() {
        if (subGate()) return
        a.runOnUiThread {
            val ok = runCatching { a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + a.packageName))) }.isSuccess
            if (!ok) runCatching { a.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }
    /** App lock state for the settings page: {on, secure}. */
    @JavascriptInterface fun getLock() = org.json.JSONObject().put("on", Store.appLock(a)).put("secure", AppLock.secure(a)).toString()
    /** On: at once. Off: only after the phone's lock (else the kid just switches it off); the page redraws via kgLock(). */
    @JavascriptInterface fun setLock(v: String) {
        if (subGate()) return
        a.runOnUiThread {
            if (v == "true") { Store.setAppLock(a, true); AppLock.ok(); a.lockChanged() }
            else if (!AppLock.secure(a)) { Store.setAppLock(a, false); a.lockChanged() }
            else AppLock.ask(a) { ok -> if (ok) Store.setAppLock(a, false); a.lockChanged() }
        }
    }
    @JavascriptInterface fun setNotify(v: String) {
        if (subGate()) return
        Store.setNotify(a, v == "true")
        Push.sync(a.applicationContext)   // notify off = unregister from the relay too
        if (v == "true" && Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            a.runOnUiThread { a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
    }
    @JavascriptInterface fun getHistoryDays() = Store.historyDays(a).toString()
    @JavascriptInterface fun setHistoryDays(n: String) { if (subGate()) return; Store.setHistoryDays(a, n.toIntOrNull() ?: 0) }
    /** Rule templates (page "Mẫu luật"); same reason as getKids. */
    @JavascriptInterface fun getTpl(): String = Store.tpl(a)
    @JavascriptInterface fun setTpl(json: String) { if (subGate()) return; Store.setTpl(a, json) }
    /** Evening summary setting: `{"on": false, "at": "20:00"}` / set with on = "true"|"false" and at = "HH:mm". */
    @JavascriptInterface fun getDigest(): String = org.json.JSONObject().put("on", Store.digestOn(a)).put("at", Store.digestAt(a)).toString()
    @JavascriptInterface fun setDigest(on: String, at: String) { if (subGate()) return; Store.setDigest(a, on == "true", at) }
    @JavascriptInterface fun getNotify() = Store.notify(a).toString()
    /** "Show my kid's notifications" ([KidNotif]); off also unregisters the relay nudge (Push sends nf: false). */
    @JavascriptInterface fun getKidNotif() = Store.kidNotif(a).toString()
    @JavascriptInterface fun setKidNotif(v: String) {
        if (subGate()) return
        Store.setKidNotif(a, v == "true")
        Push.sync(a.applicationContext)
    }
    /** "true" when the OS lets us show notifications (permission + not disabled in settings). */
    @JavascriptInterface fun canNotify() = CheckJob.canNotify(a.applicationContext).toString()
    /** App language for native text (notifications): "" = phone setting, else a [Langs.ALL] code. The page translates itself. */
    @JavascriptInterface fun getLang(): String = Lang.get(a)
    /** Unknown codes are ignored. Same code = no-op. The activity declares configChanges=locale, so the WebView is never recreated. */
    @JavascriptInterface fun setLang(code: String) {
        if (subGate()) return
        if (Langs.valid(code)) Lang.set(a.applicationContext, code)
    }
    /** "true" when notifications are on in the app and allowed by Android. */
    @JavascriptInterface fun notifOn() = (Store.notify(a) && CheckJob.canNotify(a.applicationContext)).toString()
    /** Android's own notification settings page for this app. */
    @JavascriptInterface fun openNotifSettings() {
        if (subGate()) return
        a.runOnUiThread { runCatching { a.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName)) } }
    }
    /**
     * Opens Google's code scanner (Play services; no camera permission). The text arrives as `kgScan({text})`; `kgScan({st:"cancel"})`
     * when closed, `kgScan({st:"fail"})` when the scanner is unavailable (the app also shows a toast). Page validates the text.
     */
    @JavascriptInterface fun scanQr() { if (subGate()) return; a.runOnUiThread { a.scanQr() } }
    /** Picks a photo (system picker, no storage permission) and reads a QR code in it; answers like [scanQr]. */
    @JavascriptInterface fun scanImg() { if (subGate()) return; a.runOnUiThread { a.scanImg() } }
    @JavascriptInterface fun appVersion(): String = BuildConfig.VERSION_NAME
    /** The page's LAN heal (core.js relocate): the kid's address found on this Wi-Fi (NSD) and proven with its token,
     *  "" = still looking (ask again), "none" = nothing / no Wi-Fi. The page still checks /api/hello before switching. */
    @JavascriptInterface fun lanFind(id: String): String = Lan.peek(a.applicationContext, id)
    /** The page moved a kid to [url] after /api/hello matched: the background check and notification actions use it too. */
    @JavascriptInterface fun lanMoved(id: String, url: String) { if (subGate()) return; Lan.learned(a.applicationContext, id, url) }
    /** Checks GitHub now; progress and result arrive as `kgUpd({st: checking|ok|new|fail, tag})` on the page. */
    @JavascriptInterface fun checkUpdate() { if (subGate()) return; Updater.check(a) }
    /** Called by the "Check and update now" button: checks and auto-installs the parent app update too. */
    @JavascriptInterface fun updateParentNow() { if (subGate()) return; Updater.check(a, autoInstall = true) }
    /** "Update the page" button: fetch a newer UI pack now (android/shared/UiPack.kt); the page polls `/ui/pack.json` for the result. "ok" | "busy". */
    @JavascriptInterface fun uiUpdate(): String = if (subGate()) "sub" else if (Proxy.hub(a).checkAsync(0)) "ok" else "busy"
    /** Downloads release [tag] and opens the system installer: `kgUpd({st: perm|dl(pct)|inst|dlfail, tag})`. */
    @JavascriptInterface fun installUpdate(tag: String) { if (subGate()) return; Updater.install(a, tag) }
    /** "true" once after the update notification was tapped: the page opens "App settings". */
    @JavascriptInterface fun takeSettings(): String = if (MainActivity.openSettings) { MainActivity.openSettings = false; "true" } else "false"
    /** A notification tap asked for one kid: `{"target","id"}` once (then ""), so the page opens that kid instead of the list. */
    @JavascriptInterface fun takeOpen(): String {
        val h = MainActivity.openKid ?: return ""
        MainActivity.openKid = null
        val k = Notif.kidOf(a, h) ?: return ""
        return org.json.JSONObject().put("target", k.target).put("id", k.id).toString()
    }
}

class MainActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))   // in-app language (Android 8-12)
    private var web: WebView? = null
    private var chooser: android.webkit.ValueCallback<Array<android.net.Uri>>? = null
    private var mediaAsk: android.webkit.PermissionRequest? = null   // video call (ui/assets/call.js): waits for the Android camera + mic answer

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req != REQ_MEDIA) return
        val r = mediaAsk ?: return; mediaAsk = null
        if (res.isNotEmpty() && res.all { it == PackageManager.PERMISSION_GRANTED }) r.grant(r.resources) else r.deny()
    }

    /** Where the camera app writes a chat photo / video (FileProvider "cam"), null = the picker is open. */
    private var camOut: android.net.Uri? = null

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: android.content.Intent?) {
        if (req == AppLock.REQ) { AppLock.result(res == RESULT_OK); return }
        if (req == REQ_IMG) { val u = data?.data; if (res == RESULT_OK && u != null) readQr(u) else scanSend(org.json.JSONObject().put("st", "cancel")); return }
        if (req != REQ_PICK) return super.onActivityResult(req, res, data)
        val cb = chooser ?: return
        chooser = null
        val cam = camOut; camOut = null
        if (cam != null) { cb.onReceiveValue(if (res == RESULT_OK) arrayOf(cam) else null); return }
        val uris: Array<android.net.Uri>? = if (res != RESULT_OK || data == null) null else {
            val c = data.clipData
            if (c != null) Array(c.itemCount) { c.getItemAt(it).uri } else data.data?.let { arrayOf(it) }
        }
        cb.onReceiveValue(uris)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Sub.init(applicationContext)   // 30-min trial clock + unique code (no popup on start)
        takeOpen(intent); takeSettings(intent)
        val proxy = proxy ?: Proxy(applicationContext, Store.pickPort(applicationContext)).also {
            if (!it.start()) { Toast.makeText(this, getString(R.string.err_port), Toast.LENGTH_LONG).show(); finish(); return }
            proxy = it
        }
        CheckJob.channel(this)
        // no cold permission prompt on a fresh install: the bridge asks when the first kid is added (setKids). Upgrades with kids ask here.
        if (Build.VERSION.SDK_INT >= 33 && Store.notify(this) && Logic.parseKids(Store.kids(this)).isNotEmpty() && !Store.notifAsked(this) &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) { Store.setNotifAsked(this); requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        CheckJob.schedule(this)
        Push.sync(applicationContext)

        val origin = "http://127.0.0.1:${proxy.port}"
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= 27 && !dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        val w = WebView(this)
        w.setBackgroundColor(if (dark) android.graphics.Color.BLACK else 0xFFF2F2F7.toInt())
        web = w
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false   // the kid's picture + sound start when the call connects
        }
        w.addJavascriptInterface(Bridge(this), "KGApp")
        w.setDownloadListener { url, _, cd, mime, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:") || url.startsWith("$origin/"))
                w.evaluateJavascript(Downloads.script(url, cd, mime), null)
        }
        w.webChromeClient = object : android.webkit.WebChromeClient() {
            // video call: camera + mic for our own page only (the 127.0.0.1 proxy origin), asked from Android the first time
            override fun onPermissionRequest(r: android.webkit.PermissionRequest) {
                val ok = r.origin.toString().trimEnd('/') == origin.trimEnd('/') && r.resources.all {
                    it == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                if (!ok) { r.deny(); return }
                val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (need.isEmpty()) { r.grant(r.resources); return }
                mediaAsk?.deny(); mediaAsk = r
                requestPermissions(need.toTypedArray(), REQ_MEDIA)
            }
            override fun onShowFileChooser(v: WebView, cb: android.webkit.ValueCallback<Array<android.net.Uri>>, p: FileChooserParams): Boolean {
                chooser?.onReceiveValue(null)
                chooser = cb
                // <input capture> (chat "Chụp ảnh" / "Quay video"): the camera app, not the file picker (owner 2026-11-20)
                // the app declares CAMERA, so the capture intent needs it granted (else SecurityException): ask, the parent taps again
                if (p.isCaptureEnabled && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    chooser = null; cb.onReceiveValue(null)
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
                    Toast.makeText(this@MainActivity, R.string.cam_again, Toast.LENGTH_LONG).show()
                    return true
                }
                if (p.isCaptureEnabled) {
                    val video = p.acceptTypes.any { it.startsWith("video") }
                    val ok = runCatching {
                        val dir = java.io.File(cacheDir, "cam").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                        val f = java.io.File(dir, "kg_" + System.currentTimeMillis() + if (video) ".mp4" else ".jpg")
                        val u = androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
                        camOut = u
                        val ci = android.content.Intent(if (video) android.provider.MediaStore.ACTION_VIDEO_CAPTURE else android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                            .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, u)
                            .addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivityForResult(ci, REQ_PICK); true
                    }.getOrDefault(false)
                    if (ok) return true
                    camOut = null   // no camera app: fall back to the picker
                }
                val i = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, p.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                try { startActivityForResult(i, REQ_PICK) } catch (e: Exception) { chooser = null; cb.onReceiveValue(null); Toast.makeText(this@MainActivity, R.string.files_nopicker, Toast.LENGTH_LONG).show() }
                return true
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (Sub.isLocked(applicationContext)) { runOnUiThread { openSubDialog() }; return true }
                if (r.url.toString().startsWith("$origin/")) return false
                // https links the page shows (Google Maps, OSM copyright) open outside: the Maps app, or the browser
                if (r.url.scheme == "https" && r.hasGesture()) runCatching {
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, r.url).addCategory(android.content.Intent.CATEGORY_BROWSABLE))
                }
                return true
            }
            override fun onPageFinished(v: WebView, url: String?) {
                if (BuildConfig.SUB_REQUIRED) v.evaluateJavascript(SUB_GUARD_JS, null)
            }
            // nothing but our own proxy (and the map tiles / Google Maps embed the page uses) may be reached from the WebView
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url.toString()
                val h = r.url.host.orEmpty()
                val mapOk = r.url.scheme == "https" && (h in setOf("tile.openstreetmap.de", "tile.openstreetmap.org", "maps.google.com", "www.google.com") || h.endsWith(".gstatic.com") || h.endsWith(".googleapis.com"))
                return if (u.startsWith("$origin/") || mapOk || u.startsWith("data:") || u.startsWith("blob:")) null
                else WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
            }
            // Android killed the page renderer (low memory, cheap phones): without this the whole app dies with it
            override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean {
                if (web === v) web = null
                runCatching { (v.parent as? android.view.ViewGroup)?.removeView(v); v.destroy() }
                recreate()
                return true
            }
        }
        // the lock screen sits on top of the page (AppLock); the page stays loaded underneath
        val root = android.widget.FrameLayout(this)
        root.addView(w)
        cover = lockCover().also { root.addView(it) }
        setContentView(root)
        // debug build only: lets scripts/shots/shoot.mjs --cdp drive the real Android WebView (layout bugs desktop Chrome misses)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        // never restoreState: the cookie secret changes with the process, page state lives in JS/localStorage
        w.loadUrl("$origin/s/${proxy.secret}")
        if (intent?.getBooleanExtra(EXTRA_SUB, false) == true && Sub.isLocked(applicationContext)) {
            intent.removeExtra(EXTRA_SUB)
            w.post { openSubDialog() }
        }
        Log.i("KGParent", "page $origin")
    }

    /** Notification tap ([Notif.openKid]): remember the kid; a running page is told at once, a loading one asks on boot. */
    private fun takeOpen(i: android.content.Intent?): Boolean {
        val h = i?.getStringExtra(Notif.EXTRA_KID)?.takeIf { it.length == 64 } ?: return false
        openKid = h
        return true
    }
    private fun takeSettings(i: android.content.Intent?): Boolean {
        if (i?.getBooleanExtra(EXTRA_SETTINGS, false) != true) return false
        openSettings = true
        return true
    }
    fun scanQr() {
        fun send(o: org.json.JSONObject) { web?.evaluateJavascript("window.kgScan && kgScan(" + o + ")", null) }
        val fail = { Toast.makeText(this, R.string.scan_fail, Toast.LENGTH_LONG).show(); send(org.json.JSONObject().put("st", "fail")); Unit }
        try {
            val opt = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, opt).startScan()
                .addOnSuccessListener { send(org.json.JSONObject().put("text", (it.rawValue ?: "").take(2000))) }
                .addOnCanceledListener { send(org.json.JSONObject().put("st", "cancel")) }
                .addOnFailureListener { fail() }
        } catch (e: Throwable) { fail() }
    }
    private fun scanSend(o: org.json.JSONObject) { web?.evaluateJavascript("window.kgScan && kgScan(" + o + ")", null) }
    fun scanImg() {
        val i = if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
            else android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(android.content.Intent.CATEGORY_OPENABLE)
        try { startActivityForResult(i, REQ_IMG) } catch (e: Exception) { Toast.makeText(this, R.string.files_nopicker, Toast.LENGTH_LONG).show(); scanSend(org.json.JSONObject().put("st", "fail")) }
    }
    /** ML Kit barcode reader (Play services model, QR only) on the picked photo; no QR -> kgScan({st:"none"}). */
    private fun readQr(u: android.net.Uri) {
        val fail = { Toast.makeText(this, R.string.scan_fail, Toast.LENGTH_LONG).show(); scanSend(org.json.JSONObject().put("st", "fail")); Unit }
        try {
            val img = com.google.mlkit.vision.common.InputImage.fromFilePath(this, u)
            val opt = com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
            com.google.mlkit.vision.barcode.BarcodeScanning.getClient(opt).process(img)
                .addOnSuccessListener { l ->
                    val txt = l.firstOrNull { !it.rawValue.isNullOrEmpty() }?.rawValue
                    scanSend(if (txt == null) org.json.JSONObject().put("st", "none") else org.json.JSONObject().put("text", txt.take(2000)))
                }
                .addOnFailureListener { fail() }
        } catch (e: Throwable) { fail() }
    }
    /** Updater -> page: one JSON state, on the main thread. */
    fun push(o: org.json.JSONObject) { runOnUiThread { web?.evaluateJavascript("window.kgUpd && kgUpd(" + o + ")", null) } }
    fun openSubDialog(force: Boolean = false) {
        Sub.showDialog(this, force) {
            web?.evaluateJavascript("window.__kgSubUnlocked && window.__kgSubUnlocked(); if (typeof reScreen === 'function' && reScreen) reScreen();", null)
            CheckJob.schedule(applicationContext)
            Push.sync(applicationContext)
        }
    }
    override fun onNewIntent(i: android.content.Intent) {
        super.onNewIntent(i)
        if (i.getBooleanExtra(EXTRA_SUB, false) && Sub.isLocked(applicationContext)) { openSubDialog(); return }
        if (takeOpen(i) or takeSettings(i)) web?.evaluateJavascript("window.kgAppOpen && kgAppOpen()", null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    // in the background the page is hidden: its poll timers skip their fetches (relay quota, battery); notifications come from CheckJob / FCM
    override fun onPause() { web?.onPause(); super.onPause() }
    override fun onResume() { super.onResume(); web?.onResume(); lockCheck(auto = true); runCatching { Proxy.hub(this).checkAsync(60_000) } }
    override fun onStop() {
        super.onStop()
        // left the app (not our own lock prompt): the 5-minute away clock starts; the page is covered for the next return
        if (!AppLock.asking && !isChangingConfigurations) { AppLock.leftAt = System.currentTimeMillis(); autoAsk = true; if (AppLock.needed(this, AppLock.leftAt + AppLockLogic.AWAY_MS)) showCover(true) }
    }

    private var cover: android.view.View? = null
    private fun showCover(on: Boolean) {
        cover?.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
        web?.visibility = if (on) android.view.View.INVISIBLE else android.view.View.VISIBLE
        // no page picture in Recents while locked (Android 13+); screenshots stay possible
        if (Build.VERSION.SDK_INT >= 33) runCatching { setRecentsScreenshotEnabled(!AppLock.guardsActions(this)) }
    }
    // the prompt is asked by itself once per return; after a cancel only the "Unlock" button asks (a cancelled prompt
    // resumes the activity, which would ask again forever)
    private var autoAsk = true
    private fun lockCheck(auto: Boolean = false) {
        if (!AppLock.needed(this)) { if (!AppLock.asking) { if (AppLock.leftAt > 0L) AppLock.leftAt = 0L; showCover(false) }; return }
        showCover(true)
        if (auto && !autoAsk) return
        autoAsk = false
        AppLock.ask(this) { ok -> if (ok) { autoAsk = true; showCover(false) } }
    }
    fun lockChanged() { lockCheck(); web?.evaluateJavascript("window.kgLock && kgLock()", null) }
    private fun lockCover(): android.view.View {
        val d = resources.displayMetrics.density
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER
            setBackgroundColor(if (dark) 0xFF000000.toInt() else 0xFFF2F2F7.toInt()); isClickable = true; visibility = android.view.View.GONE
        }
        // Apple iOS system colors: white text on #007AFF / #0A84FF
        val acc = if (dark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
        val fg = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val mute = if (dark) 0xFF98989D.toInt() else 0xFF636366.toInt()
        box.setPadding((32 * d).toInt(), 0, (32 * d).toInt(), (48 * d).toInt())
        box.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_lock); setColorFilter(acc); val p = (22 * d).toInt(); setPadding(p, p, p, p)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 24 * d; setColor(if (dark) 0xFF1C2C3E.toInt() else 0xFFE5F1FF.toInt()) }
        }, android.widget.LinearLayout.LayoutParams((88 * d).toInt(), (88 * d).toInt()))
        box.addView(android.widget.TextView(this).apply {
            text = getString(R.string.lock_title); textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(fg); gravity = android.view.Gravity.CENTER; setPadding(0, (24 * d).toInt(), 0, (6 * d).toInt())
        })
        box.addView(android.widget.TextView(this).apply {
            text = getString(R.string.lock_sub); textSize = 15f; setTextColor(mute); gravity = android.view.Gravity.CENTER; setPadding(0, 0, 0, (32 * d).toInt())
        })
        box.addView(android.widget.TextView(this).apply {
            text = getString(R.string.lock_btn); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD); isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt()); gravity = android.view.Gravity.CENTER; isClickable = true; isFocusable = true
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),
                android.graphics.drawable.GradientDrawable().apply { cornerRadius = 26 * d; setColor(acc) }, null)
            setOnClickListener { lockCheck() }
        }, android.widget.LinearLayout.LayoutParams((240 * d).toInt(), (52 * d).toInt()))
        return box
    }
    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) Sub.clearSession()
        web?.destroy(); web = null; super.onDestroy()
    }

    companion object {
        const val REQ_PICK = 71; const val REQ_IMG = 72; const val REQ_MEDIA = 73; const val REQ_CAM = 74
        @Volatile var proxy: Proxy? = null; @Volatile var openKid: String? = null; @Volatile var openSettings = false
        const val EXTRA_SETTINGS = "kg.settings"
        const val EXTRA_SUB = "kg.sub"
        // Injected only in the `sub` flavor: no popup on launch; shows a gold crown badge at top of every feature while locked and opens Go Premium on click.
        private const val SUB_GUARD_JS = """(function(){if(window.__kgSubWired)return;window.__kgSubWired=true;var SEL="button,a,[role=button],input,select,textarea,label,summary,.nav button,.tab,.row,.tile,.app,.li,.chip,.pill,.ftgo,.kid,.kg-crown,[data-go],[data-tab],[data-ft],[data-unp],[data-needupd],[data-sq]";var MARK=".card,.sec,.cl,.tile,.nav button,.tab,button.pri,.ftgo";var SVG='<svg viewBox="0 0 24 24" width="12" height="12" fill="#FFFFFF" aria-hidden="true"><path d="M3 18h18v2H3v-2zm0-2l2-9 4.5 4L12 5l2.5 6L19 7l2 9H3z"/></svg>';var obs=null,t=0;function locked(){return window.KGApp&&KGApp.subLocked&&KGApp.subLocked()==="true";}function css(){if(document.getElementById("kg-sub-css"))return;var s=document.createElement("style");s.id="kg-sub-css";s.textContent=".kg-crown-host{position:relative!important}.kg-crown{position:absolute;top:6px;right:6px;z-index:30;display:inline-flex;align-items:center;justify-content:center;width:20px;height:20px;border-radius:999px;background:linear-gradient(135deg,#FCD34D,#D97706);box-shadow:0 1px 4px rgba(0,0,0,.35);cursor:pointer;line-height:0;pointer-events:auto}";document.head.appendChild(s);}function stamp(){if(!locked())return;css();var els=document.querySelectorAll(MARK);for(var i=0;i<els.length;i++){var el=els[i];if(el.querySelector(":scope > .kg-crown"))continue;el.classList.add("kg-crown-host");var c=document.createElement("span");c.className="kg-crown";c.title="Premium";c.innerHTML=SVG;el.appendChild(c);}}function sched(){clearTimeout(t);t=setTimeout(stamp,80);}window.__kgSubUnlocked=function(){if(obs){try{obs.disconnect();}catch(e){}obs=null;}var s=document.getElementById("kg-sub-css");if(s)s.remove();var cs=document.querySelectorAll(".kg-crown");for(var i=0;i<cs.length;i++)cs[i].remove();var hs=document.querySelectorAll(".kg-crown-host");for(var j=0;j<hs.length;j++)hs[j].classList.remove("kg-crown-host");};function b(e){if(!locked())return;if(e.target&&e.target.closest&&e.target.closest(SEL)){e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();if(KGApp.subShow)KGApp.subShow();}}document.addEventListener("click",b,true);document.addEventListener("submit",b,true);document.addEventListener("change",b,true);if(locked()){stamp();if(typeof MutationObserver==="function"){obs=new MutationObserver(sched);obs.observe(document.body||document.documentElement,{childList:true,subtree:true});}}})();"""
    }
}
