package com.adir.kalkalili

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

// כלכלילי: האפליקציה טוענת את גרסת הווב, כך שכל עדכון מגיע מיד בלי להתקין APK חדש
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val home = "https://adiros1.github.io/Kalkalili/"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(0xFF0B0F17.toInt())
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true          // localStorage - שם נשמרות ההגדרות
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = true
            userAgentString = "$userAgentString KalkaliliApp"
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
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(home)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }
    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
}
