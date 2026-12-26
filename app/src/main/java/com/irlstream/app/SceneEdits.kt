package com.irlstream.app

import java.util.UUID

/** Changes to the scene list, as plain functions of the settings. The controller saves and puts on air the result. */

/** A new scene showing what is on air's background, put on air. */
fun AppSettings.addScene(): Pair<AppSettings, Scene> {
    val scene = Scene(name = "Scene ${scenes.size + 1}", cameraId = activeScene?.cameraId)
    return copy(scenes = scenes + scene, activeSceneId = scene.id) to scene
}

/** A copy right after the original; what is on air stays. */
fun AppSettings.duplicateScene(id: String): AppSettings {
    val index = scenes.indexOfFirst { it.id == id }
    if (index < 0) return this
    val original = scenes[index]
    val copy = original.copy(
        id = UUID.randomUUID().toString(),
        name = "${original.name} copy",
        layers = original.layers.map { it.copy(id = UUID.randomUUID().toString()) },
    )
    return copy(scenes = scenes.toMutableList().apply { add(index + 1, copy) })
}

fun AppSettings.moveScene(id: String, delta: Int): AppSettings {
    val list = scenes.toMutableList()
    val from = list.indexOfFirst { it.id == id }
    if (from < 0) return this
    list.add((from + delta).coerceIn(0, list.lastIndex), list.removeAt(from))
    return copy(scenes = list)
}

/** Undo in the editor: an earlier scene list. The scene on air stays on air if it is in that list. */
fun AppSettings.restoreScenes(earlier: List<Scene>, activeThen: String?): AppSettings {
    val current = activeScene?.id
    return copy(scenes = earlier, activeSceneId = if (earlier.any { it.id == current }) current else activeThen)
}

/** The last scene stays. Deleting the one on air puts the first of the rest on air. */
fun AppSettings.deleteScene(id: String): AppSettings {
    if (scenes.size <= 1) return this
    val rest = scenes.filter { it.id != id }
    return copy(scenes = rest, activeSceneId = if (activeScene?.id == id) rest.first().id else activeSceneId)
}

/** Background and audio follow the scene on air: its camera (or the phone), and RTMP server on when needed. */
fun AppSettings.withSceneInput(): AppSettings {
    val synced = withScenesSynced()
    val scene = synced.activeScene ?: return synced
    val usesCameras = scene.cameraId != null || scene.layers.any { it.kind == LayerKind.CAMERA && it.visible }
    return synced.copy(
        activeSceneId = scene.id,
        videoInput = if (scene.cameraId == null) VideoInput.PHONE else VideoInput.RTMP,
        activeCameraId = scene.cameraId ?: synced.activeCameraId,
        rtmpServerEnabled = synced.rtmpServerEnabled || usesCameras,
    )
}
