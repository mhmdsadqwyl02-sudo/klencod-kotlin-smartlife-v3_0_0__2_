package com.smartlife.manager

import android.Manifest
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var pendingText: String? = null
    private var cfgId = AppWidgetManager.INVALID_APPWIDGET_ID   // وضع إعداد ويدجت الشاشة الرئيسية
    private val host = "appassets.androidplatform.net"

    // رموز الطلبات: 11/15 نغمات الهاتف (مهام/عادات)، 14/16 ملف صوتي من الهاتف (مهام/عادات)
    private val RC_RING_TASK = 11
    private val RC_RING_HAB = 15
    private val RC_FILE_TASK = 14
    private val RC_FILE_HAB = 16

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (intent?.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE) {
            cfgId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, cfgId))
            if (cfgId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
            // «إضافة إلى الشاشة الرئيسية» من داخل التطبيق: ربط تلقائي دون عرض أي شاشة
            val pin = WidgetStore.takePendingPin(this)
            if (pin != null && WidgetStore.hasWidget(this, pin)) { cfgFinish(pin, cfgId); return }
        }
        web = WebView(this)
        setContentView(web)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = false
        }
        web.setBackgroundColor(0xFF07060A.toInt())
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = r.url.host != host
            override fun onPageFinished(v: WebView, url: String) {
                v.evaluateJavascript("applyNative(" + JSONObject.quote(Reminders.takePending(this@MainActivity)) + ")", null)
                handleIntent(this@MainActivity.intent)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                return try { startActivityForResult(p.createIntent(), 12); true } catch (e: Exception) { fileCb = null; false }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.backBtn?backBtn():false)") {
                    if (it != "true") { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        val frag = if (cfgId != AppWidgetManager.INVALID_APPWIDGET_ID)
            "#cfg=$cfgId" + (WidgetStore.mapped(this, cfgId)?.let { "&w=$it" } ?: "") else ""
        web.loadUrl("https://$host/assets/index.html$frag")
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    // توفير البطارية: إيقاف مؤقتات الصفحة تماماً عندما يكون التطبيق في الخلفية
    override fun onPause() { super.onPause(); if (::web.isInitialized) { web.onPause(); web.pauseTimers() } }
    override fun onResume() { super.onResume(); if (::web.isInitialized) { web.onResume(); web.resumeTimers() } }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE) { recreate(); return }   // إعداد ويدجت جديد أثناء فتح التطبيق
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val id = i.getStringExtra("taskId") ?: ""
        if (id.isNotEmpty()) { web.evaluateJavascript("openTask(" + JSONObject.quote(id) + ")", null); i.removeExtra("taskId") }
        val pg = i.getStringExtra("page")
        if (pg == "wg" && cfgId == AppWidgetManager.INVALID_APPWIDGET_ID) { web.evaluateJavascript("go('wg')", null); i.removeExtra("page") }
    }

    private fun cfgFinish(wid: String, id: Int) {
        WidgetStore.setMap(this, id, wid)
        WidgetRenderer.update(this, AppWidgetManager.getInstance(this), id)
        WidgetRenderer.scheduleTick(this)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }

    // ---- الموقع (لأوقات الصلاة) ----
    private fun js(code: String) { runOnUiThread { web.evaluateJavascript(code, null) } }

    private fun deliver(l: Location) { js("onLocation(${l.latitude},${l.longitude})") }

    @SuppressLint("MissingPermission")
    private fun fetchLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        var best: Location? = null
        for (p in lm.getProviders(true)) {
            try { val l = lm.getLastKnownLocation(p); if (l != null && (best == null || l.time > best.time)) best = l } catch (e: Exception) { }
        }
        if (best != null && System.currentTimeMillis() - best.time < 6 * 3600_000L) { deliver(best); return }
        val prov = when {
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (prov == null) { if (best != null) deliver(best) else js("onLocationErr('off')"); return }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(prov, null, ContextCompat.getMainExecutor(this)) { l ->
                    if (l != null) deliver(l) else js("onLocationErr('none')")
                }
            } else {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(prov, object : LocationListener {
                    override fun onLocationChanged(l: Location) { deliver(l) }
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) {}
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(p: String?, st: Int, ex: Bundle?) {}
                }, Looper.getMainLooper())
            }
        } catch (e: Exception) { js("onLocationErr('none')") }
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (rc == 2) { if (res.any { it == PackageManager.PERMISSION_GRANTED }) fetchLocation() else js("onLocationErr('denied')") }
    }

    private fun soundChanged() { web.evaluateJavascript("nativeSoundChanged()", null) }

    private fun ringtonePicker(habit: Boolean) {
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,
            RingtoneManager.TYPE_RINGTONE or RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_NOTIFICATION)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, if (habit) "صوت العادات" else "صوت التنبيه")
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Reminders.soundUri(this, habit))
        @Suppress("DEPRECATION") startActivityForResult(i, if (habit) RC_RING_HAB else RC_RING_TASK)
    }

    private fun filePicker(habit: Boolean) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
        @Suppress("DEPRECATION") startActivityForResult(i, if (habit) RC_FILE_HAB else RC_FILE_TASK)
    }

    private fun chooseSound(habit: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(if (habit) "صوت العادات" else "صوت التنبيه")
            .setItems(arrayOf("🎵 نغمات الهاتف (رنين / منبه / إشعار)", "📁 اختيار ملف صوتي من الهاتف", "🔇 صامت")) { _, w ->
                when (w) {
                    0 -> ringtonePicker(habit)
                    1 -> filePicker(habit)
                    else -> { Reminders.setSound(this, null, habit); soundChanged() }
                }
            }.show()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        super.onActivityResult(rc, res, data)
        when (rc) {
            RC_RING_TASK, RC_RING_HAB -> if (res == RESULT_OK) {
                val u = data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                Reminders.setSound(this, u, rc == RC_RING_HAB)
                soundChanged()
            }
            RC_FILE_TASK, RC_FILE_HAB -> if (res == RESULT_OK && data?.data != null) {
                val ok = Reminders.importSound(this, data.data!!, rc == RC_FILE_HAB)
                Toast.makeText(this, if (ok) "تم اختيار الصوت" else "تعذّر استخدام هذا الملف", Toast.LENGTH_SHORT).show()
                soundChanged()
            }
            12 -> { fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data)); fileCb = null }
            13 -> if (res == RESULT_OK && data?.data != null) {
                try {
                    contentResolver.openOutputStream(data.data!!)?.use { it.write((pendingText ?: "").toByteArray()) }
                    Toast.makeText(this, "تم حفظ النسخة الاحتياطية", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) { Toast.makeText(this, "تعذر حفظ الملف", Toast.LENGTH_LONG).show() }
                pendingText = null
            }
        }
    }

    private fun iconB64(d: Drawable): String {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 64, 64)
        d.draw(Canvas(bmp))
        val bo = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bo)
        return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
    }

    inner class Bridge {
        @JavascriptInterface fun sync(json: String) { try { Reminders.sync(this@MainActivity, json) } catch (e: Exception) { } }
        @JavascriptInterface fun soundName(): String = Reminders.soundName(this@MainActivity, false)
        @JavascriptInterface fun habitSoundName(): String = Reminders.soundName(this@MainActivity, true)
        @JavascriptInterface fun getVibrate(): Boolean = Reminders.vibrate(this@MainActivity)
        @JavascriptInterface fun setVibrate(v: Boolean) { Reminders.setVibrate(this@MainActivity, v) }
        @JavascriptInterface fun getSnooze(): Int = Reminders.snoozeMin(this@MainActivity)
        @JavascriptInterface fun setSnooze(m: Int) { Reminders.setSnooze(this@MainActivity, m) }
        @JavascriptInterface fun getRepeat(): Int = Reminders.repeat(this@MainActivity)
        @JavascriptInterface fun setRepeat(n: Int) { Reminders.setRepeat(this@MainActivity, n) }
        @JavascriptInterface fun canExact(): Boolean = Reminders.canExact(this@MainActivity)
        @JavascriptInterface fun test() {
            Reminders.show(this@MainActivity, "test:" + System.currentTimeMillis(), "", "تذكير تجريبي")
        }
        @JavascriptInterface fun pickSound() { runOnUiThread { chooseSound(false) } }
        @JavascriptInterface fun pickHabitSound() { runOnUiThread { chooseSound(true) } }
        @JavascriptInterface fun openAlarmSettings() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 31)
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }
        @JavascriptInterface fun saveFile(name: String, text: String) {
            runOnUiThread {
                pendingText = text
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, name)
                @Suppress("DEPRECATION") startActivityForResult(i, 13)
            }
        }

        /** كل التطبيقات القابلة للفتح في الهاتف: [{n: الاسم, p: الحزمة, i: أيقونة PNG base64}] */
        @JavascriptInterface fun listApps(): String {
            val pm = packageManager
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(q, PackageManager.ResolveInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.queryIntentActivities(q, 0)
            val arr = JSONArray()
            list.distinctBy { it.activityInfo.packageName }
                .sortedBy { it.loadLabel(pm).toString().lowercase() }
                .forEach { ri ->
                    try {
                        arr.put(JSONObject().put("n", ri.loadLabel(pm).toString())
                            .put("p", ri.activityInfo.packageName).put("i", iconB64(ri.loadIcon(pm))))
                    } catch (e: Exception) { }
                }
            return arr.toString()
        }

        @JavascriptInterface fun cfgDone(id: Int, wid: String) { runOnUiThread { cfgFinish(wid, id) } }
        @JavascriptInterface fun cfgCancel() { runOnUiThread { finish() } }
        @JavascriptInterface fun requestLocation() {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) fetchLocation()
                else requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), 2)
            }
        }
        @JavascriptInterface fun refreshWeather() { WeatherStore.refreshNow(this@MainActivity, WidgetStore.snap(this@MainActivity)) { WidgetRenderer.updateAll(this@MainActivity) } }
        @JavascriptInterface fun saveWidgets(json: String) {
            try { WidgetStore.saveSnap(this@MainActivity, json); WidgetRenderer.updateAll(this@MainActivity) } catch (e: Exception) { }
        }
        @JavascriptInterface fun saveFont(id: String, b64: String) { try { WidgetStore.saveFont(this@MainActivity, id, b64); WidgetRenderer.updateAll(this@MainActivity) } catch (e: Exception) { } }
        @JavascriptInterface fun deleteFont(id: String) { try { WidgetStore.deleteFont(this@MainActivity, id) } catch (e: Exception) { } }

        /** إضافة ويدجت إلى الشاشة الرئيسية مباشرة (أندرويد 8+). يعيد ok أو unsupported. */
        @JavascriptInterface fun pinWidget(wid: String, size: String): String {
            if (Build.VERSION.SDK_INT < 26) return "unsupported"
            val m = AppWidgetManager.getInstance(this@MainActivity)
            if (!m.isRequestPinAppWidgetSupported) return "unsupported"
            val cls = when (size) { "4x1" -> Wg4x1::class.java; "4x2" -> Wg4x2::class.java; else -> Wg2x2::class.java }
            WidgetStore.setPendingPin(this@MainActivity, wid)
            return if (m.requestPinAppWidget(ComponentName(this@MainActivity, cls), null, null)) "ok" else "unsupported"
        }

        /** يفتح التطبيق إن كان مثبتاً، وإلا يفتح الرابط (https فقط) في المتصفح. */
        @JavascriptInterface fun launchAppOrUrl(pkg: String, url: String) {
            runOnUiThread {
                val i = if (pkg.isNotEmpty()) packageManager.getLaunchIntentForPackage(pkg) else null
                if (i != null) startActivity(i)
                else if (url.startsWith("https://")) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }

        @JavascriptInterface fun launchApp(pkg: String) {
            runOnUiThread {
                val i = packageManager.getLaunchIntentForPackage(pkg)
                if (i != null) startActivity(i) else Toast.makeText(this@MainActivity, "التطبيق غير موجود", Toast.LENGTH_SHORT).show()
            }
        }
    }
}