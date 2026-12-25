package com.nrcm.attendance

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * Faithful Kotlin port of portal.py `PortalSession`.
 * Verified behaviour (2026-12-22):
 *   login success -> 302 to /Student/index ; failure -> login page with the
 *   SweetAlert text 'Invalid Roll Number or Password'.
 * The password is kept ONLY in the app's private storage on the user's own
 * device, so the login survives closing the app. It is sent only to www.nrcmec.org.
 */
class PortalClient {

    class PortalException(val kind: String, message: String) : Exception(message)

    companion object {
        private const val BASE = "https://www.nrcmec.org/Student/"
        private const val LOGIN_URL = BASE + "login.php"
        private const val ATTENDANCE_URL = BASE + "Date_wise_attendance"
        private const val LOGOUT_URL = BASE + "logout"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

        init {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }

        /** Keeps the portal session across app restarts (cookie only — never the password). */
        fun persistCookies(ctx: Context) {
            try {
                val store = (CookieHandler.getDefault() as? CookieManager)?.cookieStore ?: return
                val arr = org.json.JSONArray()
                val cookies = store.getURIs().flatMap { uri -> store.get(uri) }
                for (c in cookies) {
                    arr.put(
                        org.json.JSONObject()
                            .put("name", c.name).put("value", c.value)
                            .put("domain", c.domain ?: "").put("path", c.path ?: "/")
                            .put("secure", c.secure)
                    )
                }
                ctx.getSharedPreferences("nrcm_session", Context.MODE_PRIVATE)
                    .edit().putString("cookies", arr.toString()).apply()
            } catch (e: Exception) {
            }
        }

        /** Saves roll + password in the app's private storage so login survives app restarts. */
        fun saveCreds(ctx: Context, roll: String, pass: String) {
            ctx.getSharedPreferences("nrcm_creds", Context.MODE_PRIVATE)
                .edit().putString("roll", roll).putString("pass", pass).apply()
        }

        fun savedCreds(ctx: Context): Pair<String, String>? {
            val p = ctx.getSharedPreferences("nrcm_creds", Context.MODE_PRIVATE)
            val r = p.getString("roll", null)
            val w = p.getString("pass", null)
            return if (r != null && w != null) r to w else null
        }

        fun clearCreds(ctx: Context) {
            ctx.getSharedPreferences("nrcm_creds", Context.MODE_PRIVATE).edit().clear().apply()
        }

        fun restoreCookies(ctx: Context) {
            try {
                val s = ctx.getSharedPreferences("nrcm_session", Context.MODE_PRIVATE)
                    .getString("cookies", null) ?: return
                val store = (CookieHandler.getDefault() as? CookieManager)?.cookieStore ?: return
                val arr = org.json.JSONArray(s)
                for (i in 0 until arr.length()) {
                    try {
                        val o = arr.getJSONObject(i)
                        val c = java.net.HttpCookie(o.getString("name"), o.getString("value"))
                        c.path = o.optString("path", "/")
                        c.secure = o.optBoolean("secure", true)
                        val domain = o.optString("domain", "")
                        if (domain.isNotEmpty()) c.domain = domain
                        store.add(java.net.URI("https://www.nrcmec.org"), c)
                    } catch (e: Exception) {
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    var rollNo: String = ""

    /** Opens a URL with redirect handling; returns (finalUrl, body). */
    private fun open(urlStr: String, formBody: String?): Pair<String, String> {
        var current = urlStr
        var hops = 0
        while (hops++ < 6) {
            val conn = URL(current).openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 30000
                conn.readTimeout = 30000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", UA)
                if (formBody != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
                } else {
                    conn.requestMethod = "GET"
                }
                val code = try {
                    conn.responseCode
                } catch (e: Exception) {
                    throw PortalException("site_unavailable", "The college portal is not reachable right now.")
                }
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw PortalException("site_unavailable", "The portal returned HTTP $code.")
                    current = URL(URL(current), loc).toString()
                    continue
                }
                if (code >= 400) {
                    throw PortalException("site_unavailable", "The portal returned HTTP $code.")
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8)
                    .use(BufferedReader::readText)
                return current to body
            } finally {
                conn.disconnect()
            }
        }
        throw PortalException("site_unavailable", "Too many redirects.")
    }

    fun login(rollNo: String, password: String) {
        val body = "roll_no=" + URLEncoder.encode(rollNo, "UTF-8") +
            "&password=" + URLEncoder.encode(password, "UTF-8")
        val (finalUrl, page) = open(LOGIN_URL, body)
        if (finalUrl.contains("/Student/login") || page.contains("Invalid Roll Number or Password")) {
            throw PortalException("invalid_credentials", "Invalid Roll Number or Password")
        }
        this.rollNo = rollNo
    }

    fun fetchAttendance(): JSONObject {
        val (finalUrl, html) = open(ATTENDANCE_URL, null)
        if (finalUrl.contains("/Student/login")) {
            throw PortalException("session_expired", "Your session has expired. Please log in again.")
        }
        return PortalParser.parseAttendance(html)
    }

    fun logout() {
        try {
            open(LOGOUT_URL, null)
        } catch (e: Exception) {
            // ignore: logout is best-effort
        }
        try {
            (CookieHandler.getDefault() as? CookieManager)?.cookieStore?.removeAll()
        } catch (e: Exception) {
        }
    }
}
