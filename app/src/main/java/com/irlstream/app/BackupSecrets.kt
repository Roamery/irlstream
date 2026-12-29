package com.irlstream.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps secrets out of exported backups, working on the saved JSON form: stream keys, Wi-Fi passwords, and
 * everything in a URL that can carry one. An import fills the gaps from what this phone already has.
 */
object BackupSecrets {
    /** [url] without what may be secret: query, sign-in part, and for RTMP the last path element (the key). */
    fun stripUrl(url: String): String {
        val trimmed = url.trim()
        if ("://" !in trimmed) return ""
        val scheme = trimmed.substringBefore("://")
        val rest = trimmed.substringAfter("://").substringBefore('#').substringBefore('?')
        val host = rest.substringBefore('/').substringAfterLast('@')
        val path = rest.substringAfter('/', "").split('/').filter { it.isNotEmpty() }
        // Only RTMP has an application name in front of the key that is worth keeping.
        val kept = if (scheme.lowercase().startsWith("rtmp")) path.dropLast(1) else emptyList()
        return "$scheme://$host" + kept.joinToString("") { "/$it" }
    }

    fun strip(json: String): String {
        val o = JSONObject(json)
        o.items("profiles").forEach { it.put("url", stripUrl(it.optString("url"))) }
        o.items("cameras").forEach {
            it.put("streamKey", "")
            if (it.optString("customUrl").isNotEmpty()) it.put("customUrl", stripUrl(it.optString("customUrl")))
        }
        o.browserLayers().forEach { if (it.optString("url").isNotEmpty()) it.put("url", stripUrl(it.optString("url"))) }
        o.put("djiWifiPassword", "")
        return o.toString()
    }

    /** [imported] with the secrets [current] has for the same things. Values the file does carry win. */
    fun restore(imported: String, current: String): String {
        val o = JSONObject(imported)
        val phone = JSONObject(current)
        o.items("profiles").forEach { profile ->
            phone.items("profiles").same(profile)?.let { profile.restoreUrl("url", it.optString("url")) }
        }
        o.items("cameras").forEach { camera ->
            val mine = phone.items("cameras").same(camera) ?: return@forEach
            if (camera.optString("streamKey").isEmpty()) camera.put("streamKey", mine.optString("streamKey"))
            camera.restoreUrl("customUrl", mine.optString("customUrl"))
        }
        val layers = phone.browserLayers()
        o.browserLayers().forEach { layer ->
            layers.firstOrNull { it.optString("id") == layer.optString("id") }
                ?.let { layer.restoreUrl("url", it.optString("url")) }
        }
        if (o.optString("djiWifiPassword").isEmpty() && o.optString("djiWifiSsid") == phone.optString("djiWifiSsid")) {
            o.put("djiWifiPassword", phone.optString("djiWifiPassword"))
        }
        return o.toString()
    }

    /** Takes over this phone's URL only if the file's one is that URL with the secret parts left out. */
    private fun JSONObject.restoreUrl(field: String, mine: String) {
        val theirs = optString(field)
        if (theirs.isNotEmpty() && theirs == stripUrl(mine)) put(field, mine)
    }

    /** By id, else by name: a fresh install has its own ids. */
    private fun List<JSONObject>.same(other: JSONObject): JSONObject? =
        firstOrNull { it.optString("id") == other.optString("id") }
            ?: firstOrNull { it.optString("name") == other.optString("name") }

    private fun JSONObject.items(name: String): List<JSONObject> = optJSONArray(name).orEmpty()

    private fun JSONArray?.orEmpty(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    private fun JSONObject.browserLayers(): List<JSONObject> =
        items("scenes").flatMap { it.items("layers") }.filter { it.optString("kind") == LayerKind.BROWSER.name }
}
