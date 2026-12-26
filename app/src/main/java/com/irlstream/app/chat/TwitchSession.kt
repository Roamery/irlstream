package com.irlstream.app.chat

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.AppSettings

private const val TAG = "stream"
/** [TwitchSession.viewers] when the channel is not live on Twitch (yet). */
const val VIEWERS_NOT_LIVE = -1

/** Everything Twitch: chat on the phone screen, signing in, and the viewer count while live. Main thread. */
class TwitchSession(
    context: Context,
    private val settings: () -> AppSettings,
    /** The user wants to be live right now. */
    private val live: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    val chat = TwitchChat()
    private val auth = TwitchAuth(context)
    var chatVisible by mutableStateOf(false)
        private set
    /** Signed-in Twitch account, or null. */
    var login by mutableStateOf(auth.login)
        private set
    /** Progress of signing in: the code to enter, or an error. Empty when idle. */
    var signInText by mutableStateOf("")
        private set
    /** Where to enter the code; the settings screen opens it in the browser. */
    var signInUrl by mutableStateOf<String?>(null)
        private set
    @Volatile private var signInGeneration = 0

    /**
     * Viewers on the Twitch channel (Settings › Chat, else the signed-in account) while live: null = unknown
     * (offline here, not signed in, or not checked yet), [VIEWERS_NOT_LIVE] = Twitch doesn't show the stream yet.
     */
    var viewers by mutableStateOf<Int?>(null)
        private set
    private var viewersCheckedAt = 0L
    private var viewersBusy = false

    /** Every 30 s while live (Twitch updates the number about once a minute). Called once a second. */
    fun tickViewers() {
        val s = settings()
        val clientId = s.twitchClientId.trim()
        val channel = s.twitchChannel.trim().ifBlank { login.orEmpty() }
        if (!s.twitchViewerCount || !live() || login == null || clientId.isEmpty() || channel.isEmpty()) {
            viewers = null
            viewersCheckedAt = 0L
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (viewersBusy || (viewersCheckedAt != 0L && now - viewersCheckedAt < 30_000)) return
        viewersBusy = true
        viewersCheckedAt = now
        Thread {
            val result = runCatching {
                auth.ensureValid(clientId) // refreshes an expired token
                auth.viewerCount(clientId, channel)
            }
            main.post {
                viewersBusy = false
                if (!live()) return@post
                result.onSuccess { viewers = it ?: VIEWERS_NOT_LIVE }
                    .onFailure { Log.w(TAG, "Twitch viewer count: ${it.message}") }
            }
        }.start()
    }

    fun toggleChat() {
        chatVisible = !chatVisible
        if (chatVisible) refreshChat()
    }

    /** The chat shown follows the channel and Client ID in settings. */
    fun settingsChanged(old: AppSettings) {
        val s = settings()
        if (chatVisible && (s.twitchChannel != old.twitchChannel || s.twitchClientId != old.twitchClientId)) refreshChat()
    }

    /** (Re)connects chat to the configured channel, signed in when possible. */
    fun refreshChat() {
        val s = settings()
        Thread {
            val signedIn = auth.ensureValid(s.twitchClientId.trim())
            val token = if (signedIn != null) auth.accessToken else null
            main.post {
                login = signedIn ?: auth.login.takeIf { auth.accessToken != null }
                chat.connect(s.twitchChannel.ifBlank { signedIn.orEmpty() }, token, signedIn)
            }
        }.start()
    }

    fun signIn(clientId: String) {
        val id = clientId.trim()
        if (id.isEmpty()) {
            signInText = "Enter your Twitch app's Client ID first."
            return
        }
        val generation = ++signInGeneration
        signInText = "Asking Twitch for a code…"
        Thread {
            try {
                val code = auth.startDeviceFlow(id)
                main.post {
                    signInText = "Enter the code ${code.userCode} at ${code.verificationUri.removePrefix("https://")}"
                    signInUrl = code.verificationUri
                }
                val signedIn = auth.waitForSignIn(id, code) { generation != signInGeneration }
                main.post {
                    if (generation != signInGeneration) return@post
                    signInUrl = null
                    if (signedIn != null) {
                        login = signedIn
                        signInText = ""
                        chat.disconnect()
                        refreshChat()
                    } else {
                        signInText = "The code expired. Try again."
                    }
                }
            } catch (e: Exception) {
                main.post { signInText = "Twitch sign-in failed: ${e.message}" }
            }
        }.start()
    }

    fun signOut() {
        signInGeneration++
        auth.signOut()
        login = null
        signInText = ""
        signInUrl = null
        chat.disconnect()
        if (chatVisible) refreshChat()
    }
}
