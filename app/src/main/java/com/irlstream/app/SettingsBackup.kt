package com.irlstream.app

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Export / import of everything you set up: settings, stream profiles, cameras, scenes and the scene images, as
 * one .zip. Stream keys and passwords are left out ([BackupSecrets]), as is the Twitch sign-in.
 */
object SettingsBackup {
    private const val SETTINGS = "settings.json"
    private const val IMAGES = "images/"

    fun export(context: Context, settings: AppSettings, to: Uri) {
        val images = File(context.filesDir, "images")
        context.contentResolver.openOutputStream(to, "wt")!!.use { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry(SETTINGS))
                zip.write(BackupSecrets.strip(SettingsStore.toJson(settings)).toByteArray())
                zip.closeEntry()
                images.listFiles()?.filter { it.isFile }?.forEach { file ->
                    zip.putNextEntry(ZipEntry(IMAGES + file.name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    /**
     * Reads a backup; images are restored into app storage. What the file leaves out is taken from [current].
     * Returns the settings, or null if it is no backup.
     */
    fun import(context: Context, from: Uri, current: AppSettings): AppSettings? {
        val images = File(context.filesDir, "images").apply { mkdirs() }
        var settings: AppSettings? = null
        context.contentResolver.openInputStream(from)!!.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when {
                        entry.name == SETTINGS -> settings = SettingsStore.fromJson(
                            BackupSecrets.restore(zip.readBytes().decodeToString(), SettingsStore.toJson(current)),
                        )
                        entry.name.startsWith(IMAGES) && !entry.isDirectory -> {
                            val name = File(entry.name).name // no paths from the file, only a plain file name
                            if (name.isNotEmpty()) File(images, name).outputStream().use { zip.copyTo(it) }
                        }
                    }
                }
            }
        }
        // Scene images point at app storage; keep them pointing at the restored files.
        return settings?.let { s ->
            s.copy(blackoutMediaPath = s.blackoutMediaPath?.let { File(images, File(it).name).absolutePath }, scenes = s.scenes.map { scene ->
                scene.copy(layers = scene.layers.map { l ->
                    l.imagePath?.takeIf { it.isNotEmpty() }?.let { l.copy(imagePath = File(images, File(it).name).absolutePath) } ?: l
                })
            })
        }
    }
}