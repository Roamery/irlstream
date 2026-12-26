package com.irlstream.app.chat

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory

data class ChatMessage(
    val id: Long,
    val name: String,
    val color: Int?,
    val parts: List<ChatPart>,
    val system: Boolean = false,
)

/**
 * Twitch chat over IRC (TLS, irc.chat.twitch.tv:6697). Without a token it reads anonymously; with one it can also
 * send. Reconnects on its own. Only for the phone's screen: chat is never drawn into the stream.
 */
class TwitchChat {
    private val main = Handler(Looper.getMainLooper())

    val messages = mutableStateListOf<ChatMessage>()
    var status by mutableStateOf("")
        private set
    var canSend by mutableStateOf(false)
        private set

    /** One connection to one channel as one user. Replaced, never changed, so an old one's news is dropped. */
    private class Session(val channel: String, val token: String?, val login: String?) {
        @Volatile var socket: Socket? = null
        /** Set once the channel is joined; sending needs it. */
        @Volatile var writer: OutputStreamWriter? = null

        val signedIn: Boolean get() = token != null && login != null

        fun send(line: String) {
            val w = writer ?: return
            synchronized(w) { w.write("$line\r\n"); w.flush() }
        }
    }

    @Volatile private var current: Session? = null
    /** The channel whose messages are on screen. */
    private var channel = ""
    private var nextId = 0L
    private val emotes = ThirdPartyEmotes()
    private fun textOnly(s: String) = listOf<ChatPart>(ChatPart.Text(s))

    /** Connects to [channel] (without #); [token]/[login] for sending, else read-only. Restarts if anything changed. */
    fun connect(channel: String, token: String?, login: String?) {
        val ch = channel.trim().removePrefix("#").lowercase()
        current?.let { if (it.channel == ch && it.login == login) return }
        disconnect()
        if (ch != this.channel) {
            messages.clear() // a different chat: no old messages
            this.channel = ""
        }
        if (ch.isEmpty()) {
            status = "Set your Twitch channel in Settings › Chat"
            return
        }
        this.channel = ch
        val session = Session(ch, token, login)
        current = session
        Thread({ run(session) }, "twitch-chat").apply { isDaemon = true }.start()
    }

    fun disconnect() {
        val old = current
        current = null
        runCatching { old?.socket?.close() }
        canSend = false
    }

    /** Sends [text] to the channel; shows it at once (Twitch doesn't echo your own messages). */
    fun send(text: String): Boolean {
        val msg = text.replace('\n', ' ').trim()
        val session = current ?: return false
        if (msg.isEmpty() || !canSend || session.writer == null) return false
        Thread {
            runCatching { session.send("PRIVMSG #${session.channel} :$msg") }
                .onFailure { Log.w(TAG, "Send failed: ${it.message}") }
        }.start()
        add(session, ChatMessage(nextId++, session.login ?: "you", null, ThirdPartyEmotes.parse(msg, null, emotes)))
        return true
    }

    private fun run(session: Session) {
        var backoffMs = 1000L
        fun live() = current === session
        while (live()) {
            var socket: Socket? = null
            try {
                val s = SSLSocketFactory.getDefault().createSocket() as Socket
                socket = s
                s.connect(InetSocketAddress("irc.chat.twitch.tv", 6697), 10_000)
                s.soTimeout = 6 * 60_000 // Twitch pings every ~5 minutes
                session.socket = s
                val w = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
                val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                fun cmd(line: String) = synchronized(w) { w.write("$line\r\n"); w.flush() }
                cmd("CAP REQ :twitch.tv/tags twitch.tv/commands")
                if (session.signedIn) {
                    cmd("PASS oauth:${session.token}")
                    cmd("NICK ${session.login}")
                } else {
                    cmd("NICK justinfan${(10000..99999).random()}")
                }
                cmd("JOIN #${session.channel}")
                session.writer = w
                while (live()) {
                    val line = r.readLine() ?: break
                    handle(session, line, ::cmd)
                    // Joined: after the next drop, try again quickly.
                    if (line.contains(":tmi.twitch.tv ROOMSTATE ")) backoffMs = 1000L
                }
            } catch (e: Exception) {
                if (live()) Log.w(TAG, "Chat connection lost: ${e.message}")
            }
            runCatching { socket?.close() }
            session.writer = null
            if (!live()) break
            post(session) {
                canSend = false
                status = "Chat reconnecting…"
            }
            Thread.sleep(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000)
        }
    }

    private fun handle(session: Session, line: String, cmd: (String) -> Unit) {
        if (current !== session) return
        if (line.startsWith("PING")) {
            cmd("PONG" + line.removePrefix("PING"))
            return
        }
        val irc = IrcLine.parse(line) ?: return
        val tags = irc.tags
        when (irc.command) {
            "PRIVMSG" -> {
                val name = tags["display-name"]?.ifEmpty { null } ?: irc.prefix.substringBefore('!')
                val color = tags["color"]?.takeIf { it.startsWith("#") && it.length == 7 }
                    ?.let { (0xFF000000 or it.substring(1).toLong(16)).toInt() }
                var text = irc.trailing
                if (text.startsWith("\u0001ACTION ") && text.endsWith("\u0001")) text = text.removePrefix("\u0001ACTION ").removeSuffix("\u0001")
                add(session, ChatMessage(nextId++, name, color, ThirdPartyEmotes.parse(text, tags["emotes"], emotes)))
            }
            "ROOMSTATE", "366" -> {
                post(session) {
                    status = ""
                    canSend = session.signedIn
                }
                tags["room-id"]?.takeIf { it.isNotEmpty() }?.let { room -> Thread { emotes.load(room) }.start() }
            }
            "USERNOTICE" -> tags["system-msg"]?.let {
                add(session, ChatMessage(nextId++, "", null, textOnly(IrcLine.unescape(it)), system = true))
            }
            "NOTICE" -> {
                add(session, ChatMessage(nextId++, "", null, textOnly(irc.trailing), system = true))
                if (irc.trailing.contains("authentication failed", true) || irc.trailing.contains("Improperly formatted auth", true)) {
                    post(session) { status = "Twitch sign-in expired. Sign in again in Settings › Chat" }
                }
            }
            "RECONNECT" -> runCatching { session.socket?.close() }
        }
    }

    /** On the main thread, unless the session has been replaced meanwhile. */
    private fun post(session: Session, block: () -> Unit) {
        main.post { if (current === session) block() }
    }

    private fun add(session: Session, m: ChatMessage) = post(session) { addNow(m) }

    private fun addNow(m: ChatMessage) {
        messages.add(m)
        if (messages.size > MAX) messages.removeRange(0, messages.size - MAX)
    }

    companion object {
        private const val TAG = "chat"
        private const val MAX = 300
    }
}
