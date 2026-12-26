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

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: OutputStreamWriter? = null
    @Volatile private var running = false
    /** Bumped on every (re)connect: an older connection thread sees the change and stops, its messages dropped. */
    @Volatile private var generation = 0
    private var thread: Thread? = null
    private var channel = ""
    private var login: String? = null
    private var nextId = 0L
    private val emotes = ThirdPartyEmotes()
    private fun textOnly(s: String) = listOf<ChatPart>(ChatPart.Text(s))

    /** Connects to [channel] (without #); [token]/[login] for sending, else read-only. Restarts if anything changed. */
    fun connect(channel: String, token: String?, login: String?) {
        val ch = channel.trim().removePrefix("#").lowercase()
        if (running && ch == this.channel && login == this.login) return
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
        this.login = login
        running = true
        val gen = generation
        thread = Thread({ loop(ch, token, login, gen) }, "twitch-chat").apply { isDaemon = true; start() }
    }

    fun disconnect() {
        running = false
        generation++
        runCatching { socket?.close() }
        socket = null
        writer = null
        thread = null
        canSend = false
    }

    /** Sends [text] to the channel; shows it at once (Twitch doesn't echo your own messages). */
    fun send(text: String): Boolean {
        val msg = text.replace('\n', ' ').trim()
        if (msg.isEmpty() || !canSend) return false
        val w = writer ?: return false
        Thread {
            runCatching { synchronized(w) { w.write("PRIVMSG #$channel :$msg\r\n"); w.flush() } }
                .onFailure { Log.w(TAG, "Send failed: ${it.message}") }
        }.start()
        add(ChatMessage(nextId++, login ?: "you", null, ThirdPartyEmotes.parse(msg, null, emotes)))
        return true
    }

    private fun loop(ch: String, token: String?, user: String?, gen: Int) {
        var backoffMs = 1000L
        fun live() = running && gen == generation
        var s0: Socket? = null
        while (live()) {
            try {
                val s = SSLSocketFactory.getDefault().createSocket() as Socket
                s.connect(InetSocketAddress("irc.chat.twitch.tv", 6697), 10_000)
                s.soTimeout = 6 * 60_000 // Twitch pings every ~5 minutes
                socket = s
                s0 = s
                val w = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
                val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                fun cmd(line: String) = synchronized(w) { w.write("$line\r\n"); w.flush() }
                cmd("CAP REQ :twitch.tv/tags twitch.tv/commands")
                val signedIn = token != null && user != null
                if (signedIn) {
                    cmd("PASS oauth:$token")
                    cmd("NICK $user")
                } else {
                    cmd("NICK justinfan${(10000..99999).random()}")
                }
                cmd("JOIN #$ch")
                writer = w
                while (live()) {
                    val line = r.readLine() ?: break
                    handle(line, signedIn, gen, ::cmd)
                    // Joined: after the next drop, try again quickly.
                    if (line.contains(":tmi.twitch.tv ROOMSTATE ")) backoffMs = 1000L
                }
            } catch (e: Exception) {
                if (live()) Log.w(TAG, "Chat connection lost: ${e.message}")
            }
            runCatching { s0?.close() }
            if (!live()) break
            writer = null
            main.post { canSend = false }
            main.post { status = "Chat reconnecting…" }
            Thread.sleep(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000)
        }
    }

    private fun handle(line: String, signedIn: Boolean, gen: Int, cmd: (String) -> Unit) {
        if (gen != generation) return
        if (line.startsWith("PING")) {
            cmd("PONG" + line.removePrefix("PING"))
            return
        }
        // [@tags] :prefix COMMAND params :trailing
        var rest = line
        var tags = emptyMap<String, String>()
        if (rest.startsWith("@")) {
            val sp = rest.indexOf(' ')
            tags = rest.substring(1, sp).split(';').associate { t ->
                val eq = t.indexOf('=')
                if (eq < 0) t to "" else t.substring(0, eq) to t.substring(eq + 1)
            }
            rest = rest.substring(sp + 1)
        }
        val prefix = if (rest.startsWith(":")) rest.substring(1, rest.indexOf(' ')).also { rest = rest.substring(rest.indexOf(' ') + 1) } else ""
        val trailingAt = rest.indexOf(" :")
        val trailing = if (trailingAt >= 0) rest.substring(trailingAt + 2) else ""
        val command = rest.substringBefore(' ')
        when (command) {
            "PRIVMSG" -> {
                val name = tags["display-name"]?.ifEmpty { null } ?: prefix.substringBefore('!')
                val color = tags["color"]?.takeIf { it.startsWith("#") && it.length == 7 }
                    ?.let { (0xFF000000 or it.substring(1).toLong(16)).toInt() }
                var text = trailing
                if (text.startsWith("\u0001ACTION ") && text.endsWith("\u0001")) text = text.removePrefix("\u0001ACTION ").removeSuffix("\u0001")
                add(ChatMessage(nextId++, name, color, ThirdPartyEmotes.parse(text, tags["emotes"], emotes)))
            }
            "ROOMSTATE", "366" -> {
                main.post {
                    status = ""
                    canSend = signedIn
                }
                tags["room-id"]?.takeIf { it.isNotEmpty() }?.let { room -> Thread { emotes.load(room) }.start() }
            }
            "USERNOTICE" -> tags["system-msg"]?.let { add(ChatMessage(nextId++, "", null, textOnly(unescape(it)), system = true)) }
            "NOTICE" -> {
                add(ChatMessage(nextId++, "", null, textOnly(trailing), system = true))
                if (trailing.contains("authentication failed", true) || trailing.contains("Improperly formatted auth", true)) {
                    main.post { status = "Twitch sign-in expired. Sign in again in Settings › Chat" }
                }
            }
            "RECONNECT" -> runCatching { socket?.close() }
        }
    }

    private fun add(m: ChatMessage) {
        val gen = generation
        main.post { if (gen == generation) addNow(m) }
    }

    private fun addNow(m: ChatMessage) {
        messages.add(m)
        if (messages.size > MAX) messages.removeRange(0, messages.size - MAX)
    }

    private fun unescape(s: String) = s.replace("\\s", " ").replace("\\:", ";").replace("\\\\", "\\")

    companion object {
        private const val TAG = "chat"
        private const val MAX = 300
    }
}
