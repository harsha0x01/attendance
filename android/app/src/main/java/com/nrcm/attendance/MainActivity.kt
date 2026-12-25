package com.nrcm.attendance

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Thin WebView shell.
 *
 * The UI lives on GitHub Pages (update the site on GitHub -> the app changes).
 * The web page calls API endpoints; those calls arrive here through the NRCM bridge
 * and are answered natively by PortalClient (which talks to www.nrcmec.org).
 * No backend server is needed anywhere.
 */
class MainActivity : Activity() {

    companion object {
        // =====================================================================
        //  The app UI is loaded LIVE from this URL. Update the site on GitHub
        //  (Vercel redeploys automatically) and the app changes itself.
        // =====================================================================
        private const val SITE_URL = "https://attendance-apk-azure.vercel.app/"

        @Volatile private var instance: MainActivity? = null

        /** Called by the auto-refresh tick when new data arrives while the app is open. */
        fun pokeAutoRefresh(data: JSONObject) {
            val a = instance ?: return
            a.runOnUiThread {
                try {
                    a.webView.evaluateJavascript(
                        "window.__nrcm_onAutoRefresh && __nrcm_onAutoRefresh($data)", null
                    )
                } catch (e: Exception) {
                }
            }
        }
    }

    private lateinit var webView: WebView
    private lateinit var errorView: LinearLayout
    private val portal = PortalClient()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this

        PortalClient.restoreCookies(this)          // stay logged in across app restarts
        AutoRefresh.scheduleNext(this)              // 9:30 AM - 4:00 PM, every 30 min
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true            // localStorage: planner + remember roll
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setGeolocationEnabled(false)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.safeBrowsingEnabled = false     // never show the red "dangerous site" screen for our own URL
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            setBackgroundColor(Color.WHITE)
            setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES) // saved passwords
            addJavascriptInterface(NrcmBridge(), "NRCM")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: WebResourceRequest?
                ): Boolean {
                    val host = request?.url?.host ?: return false
                    if (host.endsWith("vercel.app") || host.endsWith("github.io") || host.endsWith("githubusercontent.com")) {
                        return false // stay inside the app
                    }
                    // external links open in the browser, never inside the app
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(request.url.toString())))
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // Fullscreen guarantee: hide any preview "phone frame" the site might still show.
                    // Then feed the real device system-bar insets so the top bar clears the status
                    // bar and the bottom tabs clear the navigation bar / gesture area.
                    val density = resources.displayMetrics.density
                    val sbId = resources.getIdentifier("status_bar_height", "dimen", "android")
                    val statusBarPx = if (sbId > 0) resources.getDimensionPixelSize(sbId) else 0
                    val nbId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
                    val navBarPx = if (nbId > 0) resources.getDimensionPixelSize(nbId) else 0
                    // 3-button nav: use its real height. Gesture nav: no visible bar, so
                    // keep a comfortable floor so the tabs clear the bottom swipe zone.
                    val sabPx = if (navBarPx > 0) navBarPx else (20 * density).toInt()
                    val insets = ":root{--sat:${statusBarPx}px;--sab:${sabPx}px;}"

                    val css = "html,body{background:#F2F5FA!important;padding:0!important;margin:0!important;" +
                        "gap:0!important;display:block!important}" +
                        ".phone{width:100%!important;height:100vh!important;border-radius:0!important;" +
                        "padding:0!important;box-shadow:none!important;background:#F2F5FA!important}" +
                        ".phone::after{display:none!important}" +
                        ".phone-screen{border-radius:0!important}" +
                        ".status-bar{display:none!important}.caption{display:none!important}" +
                        insets
                    view?.evaluateJavascript(
                        "(function(){var s=document.createElement('style');s.textContent='$css';document.head.appendChild(s);})()",
                        null
                    )
                }

                override fun onReceivedError(
                    view: WebView?, request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) showError()
                }
            }
        }

        errorView = buildErrorView()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(
                webView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                errorView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        setContentView(root)
        errorView.visibility = View.GONE

        // Light (white) status-bar icons so they read cleanly on the purple bar
        // (a dark icon would be hard to see on the purple background).
        if (Build.VERSION.SDK_INT >= 23) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }

        webView.loadUrl(SITE_URL)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun buildErrorView(): LinearLayout {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.WHITE)
        }
        val msg = TextView(this).apply {
            text = "Cannot load the app.\nCheck your internet connection and try again."
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(68, 80, 106))
        }
        val retry = Button(this).apply {
            text = "Retry"
            setOnClickListener {
                errorView.visibility = View.GONE
                webView.visibility = View.VISIBLE
                webView.loadUrl(SITE_URL)
            }
        }
        layout.addView(msg)
        layout.addView(retry)
        return layout
    }

    private fun showError() {
        runOnUiThread {
            webView.visibility = View.GONE
            errorView.visibility = View.VISIBLE
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    // ------------------------------------------------------------------ bridge
    private inner class NrcmBridge {
        @JavascriptInterface
        fun request(id: String, url: String, optsJson: String) {
            thread {
                val resp = handleApi(url, optsJson)
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.__nrcm_cb_$id && __nrcm_cb_$id($resp)", null
                    )
                }
            }
        }
    }

    /** Mirrors server.py: same statuses and JSON shapes. */
    private fun handleApi(url: String, optsJson: String): JSONObject {
        return try {
            val opts = JSONObject(optsJson)
            val method = opts.optString("method", "GET").uppercase()
            when {
                url.endsWith("/api/login") && method == "POST" -> {
                    val body = JSONObject(opts.optString("body", "{}"))
                    val roll = body.optString("rollNo", "").trim()
                    val pass = body.optString("password", "")
                    if (roll.isEmpty() || pass.isEmpty()) {
                        api(400, JSONObject()
                            .put("error", "Roll number and password are required.")
                            .put("kind", "bad_request"))
                    } else {
                        portal.login(roll, pass)
                        PortalClient.persistCookies(this)
                        PortalClient.saveCreds(this, roll, pass)   // stay logged in across app restarts
                        api(200, JSONObject().put("ok", true).put("rollNo", roll))
                    }
                }

                url.endsWith("/api/attendance") -> {
                    val data = try {
                        portal.fetchAttendance()
                    } catch (e: PortalClient.PortalException) {
                        if (e.kind == "session_expired") {
                            // Session died while the app was closed — log in again
                            // silently with the credentials saved on this device.
                            val creds = PortalClient.savedCreds(this) ?: throw e
                            try {
                                portal.login(creds.first, creds.second)
                                PortalClient.persistCookies(this)
                                portal.fetchAttendance()
                            } catch (e2: PortalClient.PortalException) {
                                if (e2.kind == "invalid_credentials") PortalClient.clearCreds(this)
                                throw e2
                            }
                        } else throw e
                    }
                    if (portal.rollNo.isEmpty()) {
                        PortalClient.savedCreds(this)?.let { portal.rollNo = it.first }
                    }
                    data.put("rollNo", portal.rollNo)
                    PortalClient.persistCookies(this)
                    api(200, data)
                }

                url.endsWith("/api/logout") && method == "POST" -> {
                    portal.logout()
                    PortalClient.clearCreds(this)      // explicit logout = full logout
                    PortalClient.persistCookies(this)   // saves the now-cleared session
                    api(200, JSONObject().put("ok", true))
                }

                else -> api(404, JSONObject().put("error", "Not found").put("kind", "not_found"))
            }
        } catch (e: PortalClient.PortalException) {
            if (e.kind == "site_unavailable") {
                JSONObject().put("networkError", true)   // -> UI shows "Server unreachable"
            } else {
                val status =
                    if (e.kind == "invalid_credentials" || e.kind == "session_expired") 401 else 502
                api(status, JSONObject().put("error", e.message).put("kind", e.kind))
            }
        } catch (e: Exception) {
            JSONObject().put("networkError", true)
        }
    }

    private fun api(status: Int, json: JSONObject): JSONObject =
        JSONObject().put("status", status).put("json", json)
}
