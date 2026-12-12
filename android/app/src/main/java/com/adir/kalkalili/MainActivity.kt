package com.adir.kalkalili

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject

// כלכלילי: האפליקציה טוענת את גרסת הווב, כך שכל עדכון מגיע מיד בלי להתקין APK חדש
class MainActivity : ComponentActivity() {
    private var openReq = ""
    private lateinit var web: WebView
    private val home = "https://adiros1.github.io/Kalkalili/"
    private var geoCb: GeolocationPermissions.Callback? = null
    private var geoOrigin: String? = null

    // שלב 1: מיקום רגיל + התראות. שלב 2: מיקום "תמיד" (רק אחרי שלב 1, כך אנדרואיד דורש)
    private val askFg = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        geoCb?.invoke(geoOrigin, Geo.hasFine(this), false); geoCb = null
        if (Geo.hasFine(this) && !Geo.hasBackground(this) && pendingEnable) askBackground()
        else afterPermissions()
    }
    private val askBg = registerForActivityResult(ActivityResultContracts.RequestPermission()) { afterPermissions() }
    private var pendingEnable = false

    private fun askBackground() {
        if (Build.VERSION.SDK_INT >= 30) {
            // באנדרואיד 11+ זה נפתח במסך ההגדרות - צריך לבחור "אפשר כל הזמן"
            askBg.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else if (Build.VERSION.SDK_INT >= 29) askBg.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        else afterPermissions()
    }

    private fun afterPermissions() {
        pendingEnable = false
        Geo.register(this)
        js("window.onNativeGeo && window.onNativeGeo(${JSONObject.quote(state())})")
    }

    private fun state(): String = when {
        !Geo.hasFine(this) -> "nofine"
        !Geo.hasBackground(this) -> "nobg"
        !Geo.hasNotify(this) -> "nonotify"
        else -> "ok"
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    inner class Bridge {
        @JavascriptInterface fun isApp() = true
        // מסך לפתוח אחרי לחיצה על התראה (למשל סיכום המחזור)
        @JavascriptInterface fun pendingOpen(): String { val v = openReq; openReq = ""; return v }
        @JavascriptInterface fun version(): Int = packageManager.getPackageInfo(packageName, 0).versionCode
        @JavascriptInterface fun geoState() = state()
        @JavascriptInterface fun setPlaces(json: String) { Geo.prefs(this@MainActivity).edit().putString("places", json).apply(); Geo.register(this@MainActivity) }
        @JavascriptInterface fun setStatus(json: String) { Geo.prefs(this@MainActivity).edit().putString("status", json).apply() }
        // "המוח" לרקע: חיבור לגיליון, תקציבים, מיפוי עסקים לקטגוריות - מאפס את הספירה מהסנכרון האחרון
        @JavascriptInterface fun setBrain(json: String) {
            val p = Geo.prefs(this@MainActivity); val o = JSONObject(json); val e = p.edit()
            p.all.keys.filter { it.startsWith("extra_") }.forEach { e.remove(it) }
            e.putString("brain", json).putString("seen", o.optJSONArray("seen")?.toString() ?: "[]").putLong("lastSync", System.currentTimeMillis()).apply()
            BudgetWidget.update(this@MainActivity); SyncWorker.schedule(this@MainActivity)
        }
        @JavascriptInterface fun setEnabled(on: Boolean) {
            Geo.prefs(this@MainActivity).edit().putBoolean("enabled", on).apply()
            if (!on) { Geo.register(this@MainActivity); return }
            runOnUiThread {
                pendingEnable = true
                val need = mutableListOf<String>()
                if (!Geo.hasFine(this@MainActivity)) { need += Manifest.permission.ACCESS_FINE_LOCATION; need += Manifest.permission.ACCESS_COARSE_LOCATION }
                if (Build.VERSION.SDK_INT >= 33 && !Geo.hasNotify(this@MainActivity)) need += Manifest.permission.POST_NOTIFICATIONS
                if (need.isNotEmpty()) askFg.launch(need.toTypedArray())
                else if (!Geo.hasBackground(this@MainActivity)) askBackground()
                else afterPermissions()
            }
        }
        @JavascriptInterface fun askNotify() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 33 && !Geo.hasNotify(this@MainActivity)) askFg.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        @JavascriptInterface fun openSettings() = runOnUiThread {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        // Google Wallet payments, read from its notifications (only that app) – see WalletListener
        @JavascriptInterface fun walletOn(): Boolean = WalletListener.enabled(this@MainActivity)
        @JavascriptInterface fun walletTake(): String = WalletListener.take(this@MainActivity)
        @JavascriptInterface fun walletOpen() = runOnUiThread {
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (e: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
        @JavascriptInterface fun testNotify(placeJson: String) {
            try { Geo.notifyPlace(this@MainActivity, JSONObject(placeJson), true) } catch (e: Exception) {}
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openReq = intent?.getStringExtra("open") ?: ""
        web = WebView(this)
        web.setBackgroundColor(0xFF0B0F17.toInt())
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true          // localStorage - שם נשמרות ההגדרות
            databaseEnabled = true
            setGeolocationEnabled(true)
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString KalkaliliApp"
        }
        web.addJavascriptInterface(Bridge(), "KalkaliliNative")
        web.webChromeClient = object : WebChromeClient() {
            // "הוסף את המקום שאני נמצא בו"
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                if (Geo.hasFine(this@MainActivity)) callback.invoke(origin, true, false)
                else { geoCb = callback; geoOrigin = origin; askFg.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                // האתר עצמו נשאר באפליקציה; קישורים חיצוניים נפתחים בדפדפן
                if (u.host == "adiros1.github.io" && u.path?.startsWith("/Kalkalili") == true) return false
                if (u.host?.endsWith("google.com") == true || u.host?.endsWith("googleusercontent.com") == true) return false
                startActivity(Intent(Intent.ACTION_VIEW, u)); return true
            }
        }
        // כפתור "חזור": חוזר למסך הקודם באפליקציה, ויוצא רק מהמסך הראשי
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(home)
        SyncWorker.schedule(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val o = intent.getStringExtra("open") ?: ""
        if (o.isNotEmpty()) { openReq = o; web.evaluateJavascript("window.kalkOpen && kalkOpen()", null) }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }
    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() {
        super.onResume(); web.onResume()
        // חזרה ממסך ההגדרות - לעדכן את מצב ההרשאות
        js("window.onNativeGeo && window.onNativeGeo(${JSONObject.quote(state())})")
        Geo.register(this)
    }
}
