package com.irlstream.app.chat

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** A piece of a chat message: plain text or an emote image. */
sealed class ChatPart {
    data class Text(val text: String) : ChatPart()
    data class Emote(val code: String, val url: String) : ChatPart()
}

/**
 * Third-party emotes by code: BetterTTV, FrankerFaceZ and 7TV, global sets plus the channel's own (by Twitch
 * room id). Animated emotes point at their animated WebP/GIF. Later sources win on a name clash
 * (7TV over FFZ over BTTV), as in most chat clients.
 */
class ThirdPartyEmotes {
    private val global = ConcurrentHashMap<String, String>()
    private val channel = ConcurrentHashMap<String, String>()
    @Volatile private var loadedRoom: String? = null
    @Volatile private var globalsLoaded = false

    fun lookup(word: String): String? = channel[word] ?: global[word]

    /** Loads globals once and the channel's emotes when the room changes. Blocking; call off the main thread. */
    fun load(roomId: String) {
        if (!globalsLoaded) {
            globalsLoaded = true
            val m = LinkedHashMap<String, String>()
            safe("BTTV global") { bttv(JSONArray(get("https://api.betterttv.net/3/cached/emotes/global")), m) }
            safe("FFZ global") { ffzSets(JSONObject(get("https://api.frankerfacez.com/v1/set/global")), m, onlyDefault = true) }
            safe("7TV global") { sevenTv(JSONObject(get("https://7tv.io/v3/emote-sets/global")).optJSONArray("emotes"), m) }
            global.putAll(m)
            Log.i(TAG, "Global emotes: ${m.size}")
        }
        if (roomId == loadedRoom) return
        loadedRoom = roomId
        val m = LinkedHashMap<String, String>()
        safe("BTTV channel") {
            val o = JSONObject(get("https://api.betterttv.net/3/cached/users/twitch/$roomId"))
            bttv(o.optJSONArray("channelEmotes"), m)
            bttv(o.optJSONArray("sharedEmotes"), m)
        }
        safe("FFZ channel") { ffzSets(JSONObject(get("https://api.frankerfacez.com/v1/room/id/$roomId")), m, onlyDefault = false) }
        safe("7TV channel") {
            sevenTv(JSONObject(get("https://7tv.io/v3/users/twitch/$roomId")).optJSONObject("emote_set")?.optJSONArray("emotes"), m)
        }
        channel.clear()
        channel.putAll(m)
        Log.i(TAG, "Channel emotes: ${m.size}")
    }

    private fun bttv(a: JSONArray?, out: MutableMap<String, String>) {
        a ?: return
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            out[e.getString("code")] = "https://cdn.betterttv.net/emote/${e.getString("id")}/2x.webp"
        }
    }

    private fun ffzSets(o: JSONObject, out: MutableMap<String, String>, onlyDefault: Boolean) {
        val sets = o.optJSONObject("sets") ?: return
        val wanted = if (onlyDefault) {
            o.optJSONArray("default_sets")?.let { a -> (0 until a.length()).map { a.get(it).toString() }.toSet() }
        } else {
            null
        }
        for (key in sets.keys()) {
            if (wanted != null && key !in wanted) continue
            val emotes = sets.getJSONObject(key).optJSONArray("emoticons") ?: continue
            for (i in 0 until emotes.length()) {
                val e = emotes.getJSONObject(i)
                val urls = e.optJSONObject("animated") ?: e.optJSONObject("urls") ?: continue
                val url = urls.optString("2").ifEmpty { urls.optString("1") }.ifEmpty { continue }
                out[e.getString("name")] = if (url.startsWith("//")) "https:$url" else url
            }
        }
    }

    private fun sevenTv(a: JSONArray?, out: MutableMap<String, String>) {
        a ?: return
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            val host = e.optJSONObject("data")?.optJSONObject("host") ?: continue
            val base = host.optString("url").let { if (it.startsWith("//")) "https:$it" else it }
            out[e.getString("name")] = "$base/2x.webp"
        }
    }

    private inline fun safe(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.i(TAG, "$what emotes: ${e.message}") // a channel without that service answers 404
        }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader().readText()
    }

    companion object {
        private const val TAG = "chat"

        fun twitchEmoteUrl(id: String) = "https://static-cdn.jtvnw.net/emoticons/v2/$id/default/dark/2.0"

        /**
         * Splits [text] into text and emotes: Twitch's own from the IRC `emotes` tag (code-point ranges), then
         * third-party ones by whole word.
         */
        fun parse(text: String, emotesTag: String?, third: ThirdPartyEmotes): List<ChatPart> {
            val cps = text.codePoints().toArray()
            val ranges = ArrayList<Triple<Int, Int, String>>()
            emotesTag?.takeIf { it.isNotEmpty() }?.split('/')?.forEach { group ->
                val id = group.substringBefore(':')
                group.substringAfter(':').split(',').forEach { r ->
                    val a = r.substringBefore('-').toIntOrNull()
                    val b = r.substringAfter('-').toIntOrNull()
                    if (a != null && b != null && a <= b && b < cps.size) ranges += Triple(a, b, id)
                }
            }
            ranges.sortBy { it.first }
            val parts = ArrayList<ChatPart>()
            fun str(from: Int, to: Int) = String(cps, from, to - from)
            fun addText(s: String) {
                // Third-party emotes are whole words.
                val words = s.split(' ')
                val buf = StringBuilder()
                words.forEachIndexed { i, w ->
                    val url = if (w.isNotEmpty()) third.lookup(w) else null
                    if (url != null) {
                        if (buf.isNotEmpty()) parts += ChatPart.Text(buf.toString()).also { buf.clear() }
                        parts += ChatPart.Emote(w, url)
                        if (i < words.lastIndex) buf.append(' ')
                    } else {
                        buf.append(w)
                        if (i < words.lastIndex) buf.append(' ')
                    }
                }
                if (buf.isNotEmpty()) parts += ChatPart.Text(buf.toString())
            }
            var pos = 0
            for ((a, b, id) in ranges) {
                if (a < pos) continue
                if (a > pos) addText(str(pos, a))
                parts += ChatPart.Emote(str(a, b + 1), twitchEmoteUrl(id))
                pos = b + 1
            }
            if (pos < cps.size) addText(str(pos, cps.size))
            return parts
        }
    }
}
