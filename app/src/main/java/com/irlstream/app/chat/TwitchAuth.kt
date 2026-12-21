package com.irlstream.app.chat

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Twitch sign-in with the device code flow (https://dev.twitch.tv/docs/authentication/getting-tokens-oauth/#device-code-grant-flow):
 * the app shows a short code, you enter it at twitch.tv/activate, and the app receives a token. Needs the Client ID
 * of a Twitch app registered as a "Public" client; there is no client secret. Tokens stay in this app's private
 * storage and are never logged.
 */
class TwitchAuth(context: Context) {
    private val prefs = context.getSharedPreferences("twitch_auth", Context.MODE_PRIVATE)

    val accessToken: String? get() = prefs.getString("access", null)
    val login: String? get() = prefs.getString("login", null)

    data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val intervalS: Int, val expiresS: Int)

    /** Step 1: ask Twitch for a code to show to the user. Blocking; call off the main thread. */
    fun startDeviceFlow(clientId: String): DeviceCode {
        val o = post("https://id.twitch.tv/oauth2/device", mapOf("client_id" to clientId, "scopes" to SCOPES))
        return DeviceCode(
            deviceCode = o.getString("device_code"),
            userCode = o.getString("user_code"),
            verificationUri = o.getString("verification_uri"),
            intervalS = o.optInt("interval", 5),
            expiresS = o.optInt("expires_in", 1800),
        )
    }

    /**
     * Step 2: poll until the user has entered the code. Returns the login name, or null if the code expired or
     * [cancelled] says stop. Blocking.
     */
    fun waitForSignIn(clientId: String, code: DeviceCode, cancelled: () -> Boolean): String? {
        val deadline = System.currentTimeMillis() + code.expiresS * 1000L
        while (System.currentTimeMillis() < deadline && !cancelled()) {
            Thread.sleep(code.intervalS * 1000L)
            val result = runCatching {
                post(
                    "https://id.twitch.tv/oauth2/token",
                    mapOf(
                        "client_id" to clientId,
                        "scopes" to SCOPES,
                        "device_code" to code.deviceCode,
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    ),
                )
            }.getOrNull() ?: continue // "authorization_pending" comes back as HTTP 400
            store(result)
            return validate()
        }
        return null
    }

    /** Makes sure the token still works, refreshing it if needed. Returns the login name, or null. Blocking. */
    fun ensureValid(clientId: String): String? {
        if (accessToken == null) return null
        validate()?.let { return it }
        val refresh = prefs.getString("refresh", null) ?: return null
        if (clientId.isEmpty()) return null
        return runCatching {
            store(
                post(
                    "https://id.twitch.tv/oauth2/token",
                    mapOf("client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refresh),
                ),
            )
            validate()
        }.onFailure { Log.w(TAG, "Twitch token refresh failed: ${it.message}") }.getOrNull()
    }

    /**
     * Viewers watching [channel] right now (Helix Get Streams, works with any user token), or null when the
     * channel is not live on Twitch. Throws on network or token errors. Blocking.
     */
    fun viewerCount(clientId: String, channel: String): Int? {
        val token = accessToken ?: throw IllegalStateException("Not signed in")
        val conn = URL("https://api.twitch.tv/helix/streams?user_login=${URLEncoder.encode(channel.lowercase(), "UTF-8")}")
            .openConnection() as HttpURLConnection
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Client-Id", clientId)
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        if (conn.responseCode != 200) throw IllegalStateException("Twitch ${conn.responseCode}")
        val data = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("data")
        return if (data.length() == 0) null else data.getJSONObject(0).getInt("viewer_count")
    }

    fun signOut() {
        prefs.edit().clear().apply()
    }

    private fun store(o: JSONObject) {
        prefs.edit()
            .putString("access", o.getString("access_token"))
            .putString("refresh", o.optString("refresh_token").ifEmpty { prefs.getString("refresh", null) })
            .apply()
    }

    private fun validate(): String? {
        val token = accessToken ?: return null
        return runCatching {
            val conn = URL("https://id.twitch.tv/oauth2/validate").openConnection() as HttpURLConnection
            conn.setRequestProperty("Authorization", "OAuth $token")
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            if (conn.responseCode != 200) return null
            val login = JSONObject(conn.inputStream.bufferedReader().readText()).getString("login")
            prefs.edit().putString("login", login).apply()
            login
        }.getOrNull()
    }

    private fun post(url: String, form: Map<String, String>): JSONObject {
        val body = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.outputStream.use { it.write(body.toByteArray()) }
        val ok = conn.responseCode in 200..299
        val text = (if (ok) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (!ok) throw IllegalStateException("Twitch ${conn.responseCode}: ${runCatching { JSONObject(text).optString("message") }.getOrDefault("")}")
        return JSONObject(text)
    }

    companion object {
        private const val TAG = "chat"
        const val SCOPES = "chat:read chat:edit"
    }
}
