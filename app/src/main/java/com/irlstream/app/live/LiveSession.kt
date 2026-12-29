package com.irlstream.app.live

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.AppSettings
import com.irlstream.app.abr.AdaptiveBitrate
import com.irlstream.app.abr.CalmBitrate
import com.irlstream.app.srtla.LinkStats
import com.irlstream.app.srtla.SrtlaClient
import com.irlstream.app.srtla.SrtlaClientListener
import com.irlstream.app.state.Connection
import com.irlstream.app.state.LiveState
import com.irlstream.app.state.attempt
import com.irlstream.app.state.canFail
import com.irlstream.app.state.liveState
import com.irlstream.app.state.retrying
import com.irlstream.app.state.succeeded
import com.irlstream.app.state.wanted
import com.pedro.common.ConnectChecker
import com.pedro.library.generic.GenericStream
import com.pedro.library.util.QueueAwareBitrateAdapter

private const val TAG = "stream"
private const val MIN_VIDEO_BITRATE = 250_000
/** Longest wait for a stopped sender to report that it is closed. */
private const val CLOSE_TIMEOUT_MS = 20_000L

/**
 * The connection to the receiver, from GO LIVE to END: transport by URL scheme, adaptive bitrate, reconnects.
 * Where it stands is one [Connection]; what exists only for one try is in that try's [Attempt], so news from an
 * earlier try is recognised and dropped. Main thread; RootEncoder's and SRTLA's callbacks are posted to it.
 */
class LiveSession(
    private val context: Context,
    private val stream: () -> GenericStream?,
    private val settings: () -> AppSettings,
    /** Sets up the encoders, before connecting from a stopped state. */
    private val prepare: () -> Boolean,
    /** Starts sending to the URL, with the picture set up for it. */
    private val startStream: (String) -> Unit,
    /** Sending stopped, which may have stopped the GL pipeline and the mic with it. */
    private val afterStop: () -> Unit,
    private val onStatus: (String) -> Unit,
) : ConnectChecker {
    private val main = Handler(Looper.getMainLooper())
    /** Until when a stopped sender may still be closing (uptime ms); 0 once it has said it is closed. */
    private var closingUntilMs = 0L
    private var connection by mutableStateOf<Connection<Attempt>>(Connection.Offline)
    val state: LiveState get() = connection.liveState
    /** The user wants to be live (connected or not yet). */
    val wanted: Boolean get() = connection.wanted
    var sendKbps by mutableStateOf(0L)
        private set
    var targetKbps by mutableStateOf(0L)
        private set
    var rttMs by mutableStateOf(0)
        private set
    var links by mutableStateOf<List<LinkStats>>(emptyList())
        private set
    /** When the first connection since GO LIVE succeeded; 0 = not yet. */
    var sinceMs by mutableStateOf(0L)
        private set

    fun start(url: String) {
        onStatus("Connecting…")
        connect(url, again = false)
    }

    private fun connect(url: String, again: Boolean) {
        val s = stream() ?: return
        val attempt = Attempt()
        connection = Connection.Connecting(attempt, again)
        if (!s.isStreaming && !s.isOnPreview && !prepare()) {
            abortLive("Encoder setup failed")
            return
        }
        val uri = Uri.parse(url)
        when (uri.scheme?.lowercase()) {
            "rtmp", "rtmps" -> {
                // Follows the send queue, not the measured bitrate: a calm (or blacked out) picture needs little, and
                // taking that for a slow connection would leave it blurry when things start moving again.
                val audio = settings().audioBitrateKbps * 1000
                if (settings().adaptiveBitrate) {
                    attempt.rtmpAdapter = QueueAwareBitrateAdapter(settings().bitrateKbps * 1000 + audio) { bitrate ->
                        attempt.calmBitrate.setTarget((bitrate - audio).coerceAtLeast(MIN_VIDEO_BITRATE))
                    }
                }
                s.getStreamClient().setReTries(1000)
                startStream(url)
            }
            "srt", "srtla" -> startSrt(attempt, uri, bonded = uri.scheme.equals("srtla", true))
            else -> abortLive("Unsupported URL. Use rtmp://, rtmps://, srt:// or srtla://")
        }
    }

    private fun startSrt(attempt: Attempt, uri: Uri, bonded: Boolean) {
        val host = uri.host
        val port = uri.port
        if (host.isNullOrEmpty() || port <= 0) {
            abortLive("SRT URL needs host and port, like srt://host:9000")
            return
        }
        onStatus(if (bonded) "Bonding networks…" else "Connecting SRT…")
        attempt.startSrt(uri, host, port, bonded)
    }

    /** Going live cannot work as set up: back to offline with the reason shown (not stuck on "Connecting"). */
    private fun abortLive(reason: String) {
        Log.w(TAG, "Cannot go live: $reason")
        stop()
        onStatus(reason)
    }

    /** Stops sending and closes the attempt; [next] says whether another one follows. */
    private fun closeAttempt(next: Connection<Attempt>) {
        val attempt = connection.attempt
        connection = next // first, so anything the closing sets off is recognised as old news
        stream()?.let {
            if (it.isStreaming) {
                closingUntilMs = SystemClock.uptimeMillis() + CLOSE_TIMEOUT_MS
                it.stopStream()
            }
        }
        afterStop()
        attempt?.close()
    }

    /** Ends being live, whatever stage it is at, and clears what belonged to it. */
    fun stop() {
        main.removeCallbacks(reconnect)
        closeAttempt(Connection.Offline)
        onStatus("")
        links = emptyList()
        sendKbps = 0
        targetKbps = 0
        sinceMs = 0
    }

    private fun handleFailure(reason: String) {
        Log.w(TAG, "Failure: $reason")
        if (!connection.canFail) return
        val url = settings().selected?.url?.trim().orEmpty()
        val isRtmp = url.startsWith("rtmp", ignoreCase = true)
        if (isRtmp && stream()?.getStreamClient()?.reTry(5000, reason, null) == true) {
            connection = connection.retrying()
            onStatus("Reconnecting: $reason")
            return
        }
        closeAttempt(Connection.WaitingToRestart)
        onStatus("Reconnecting in 5 s: $reason")
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, 5000)
    }

    private val reconnect: Runnable = Runnable {
        if (connection == Connection.WaitingToRestart) connect(settings().selected?.url?.trim().orEmpty(), again = true)
    }

    override fun onConnectionStarted(url: String) {}

    override fun onConnectionSuccess() {
        main.post {
            connection = connection.succeeded()
            val live = connection as? Connection.Live ?: return@post
            live.attempt.calmBitrate.onConnected()
            onStatus("")
            if (sinceMs == 0L) sinceMs = System.currentTimeMillis()
        }
    }

    override fun onConnectionFailed(reason: String) {
        main.post { handleFailure(reason) }
    }

    override fun onNewBitrate(bitrate: Long) {
        main.post {
            if (!connection.wanted) return@post
            sendKbps = bitrate / 1000
            connection.attempt?.calmBitrate?.onMeasured((bitrate.toInt() - settings().audioBitrateKbps * 1000).coerceAtLeast(0))
        }
    }

    override fun onStreamingStats(report: com.pedro.common.StreamingStatsReport) {
        main.post { connection.attempt?.takeIf { !it.tunnelled }?.rtmpAdapter?.onStreamingStats(report) }
    }

    override fun onDisconnect() {
        main.post {
            closingUntilMs = 0
            if (connection is Connection.Live) handleFailure("Disconnected")
        }
    }

    override fun onAuthError() {
        main.post {
            stop() // clears the text, so the reason goes after it
            onStatus("Authentication failed: check the stream key")
        }
    }

    override fun onAuthSuccess() {}

    /** One full try at reaching the receiver, with everything that exists only for it. */
    private inner class Attempt : SrtlaClientListener {
        /** Between adaptive bitrate and the encoder. */
        val calmBitrate = com.irlstream.app.abr.CalmBitrate { stream()?.setVideoBitrateOnFly(it) }
            .apply { setTarget(settings().bitrateKbps * 1000) }
        /** RTMP only. */
        var rtmpAdapter: QueueAwareBitrateAdapter? = null
        /** SRT and SRTLA only: the tunnel RootEncoder sends through, and what it needs once that is up. */
        private var srtla: SrtlaClient? = null
        private var srtUri: Uri? = null
        private var abr: AdaptiveBitrate? = null
        val tunnelled: Boolean get() = srtla != null

        private val current: Boolean get() = connection.attempt === this

        fun startSrt(uri: Uri, host: String, port: Int, bonded: Boolean) {
            srtUri = uri
            srtla = SrtlaClient(context, passThrough = !bonded, listener = this).also { it.start(host, port) }
        }

        private val abrTick = object : Runnable {
            override fun run() {
                val client = srtla ?: return
                val rtt = client.rttMs()
                abr?.update(rtt, client.packetsInFlight().toDouble())
                rttMs = rtt.toInt()
                links = client.links()
                main.postDelayed(this, 200)
            }
        }

        override fun onSrtlaReady(localPort: Int) {
            main.post {
                if (!current || stream() == null) return@post
                val uri = srtUri ?: return@post
                val path = uri.encodedPath.orEmpty()
                val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
                val localUrl = "srt://127.0.0.1:$localPort$path$query"
                Log.i(TAG, "SRT via local tunnel $localUrl")
                if (settings().adaptiveBitrate) {
                    abr = AdaptiveBitrate(settings().bitrateKbps * 1000) { bitrate ->
                        main.post {
                            if (!current) return@post
                            calmBitrate.setTarget(bitrate)
                            targetKbps = bitrate / 1000L
                        }
                    }
                }
                main.removeCallbacks(abrTick)
                main.post(abrTick)
                startWhenClosed(localUrl)
            }
        }

        /**
         * RootEncoder ignores a start while it is still closing the last connection, which takes seconds with no
         * network, and then nothing ever connects. So wait for it to finish.
         */
        private fun startWhenClosed(url: String) {
            if (!current) return
            if (SystemClock.uptimeMillis() < closingUntilMs) main.postDelayed({ startWhenClosed(url) }, 200)
            else startStream(url)
        }

        override fun onSrtlaError(message: String) {
            main.post { if (current) handleFailure(message) }
        }

        fun close() {
            main.removeCallbacks(abrTick)
            srtla?.stop()
            srtla = null
        }
    }
}
