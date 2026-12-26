package com.irlstream.app

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.UUID

private const val TAG = "stream"

/** Copies picked pictures and videos into app storage, so scenes and blackout keep them and backups include them. */
object MediaImport {
    /** A picture for a scene. Returns the stored file's path. */
    fun image(context: Context, uri: Uri): String? = runCatching { copy(context, uri, "${UUID.randomUUID()}.img") }
        .onFailure { Log.w(TAG, "Cannot import image", it) }.getOrNull()

    /** A picture, GIF or video for blackout. Returns the stored path and which it is. */
    fun blackout(context: Context, uri: Uri): Pair<String, BlackoutMediaKind>? = runCatching {
        val type = context.contentResolver.getType(uri).orEmpty()
        val kind = if (type.startsWith("video/")) BlackoutMediaKind.VIDEO else BlackoutMediaKind.IMAGE
        val suffix = if (kind == BlackoutMediaKind.VIDEO) "video" else "img"
        copy(context, uri, "blackout-${UUID.randomUUID()}.$suffix") to kind
    }.onFailure { Log.w(TAG, "Cannot import blackout media", it) }.getOrNull()

    private fun copy(context: Context, uri: Uri, name: String): String {
        val file = File(File(context.filesDir, "images").apply { mkdirs() }, name)
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        return file.absolutePath
    }
}
