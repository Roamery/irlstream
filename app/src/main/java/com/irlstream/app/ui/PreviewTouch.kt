package com.irlstream.app.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.dp
import com.irlstream.app.SceneLayer
import com.irlstream.app.StreamController

/**
 * Touch control on the shrunk picture while editing: tap a source to select it, drag to move it, pinch to resize
 * it. Locked and hidden sources are passed through.
 */
@Composable
fun PreviewTouch(controller: StreamController, state: SceneEditorState, modifier: Modifier) {
    Canvas(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val frame = frameIn(controller, size.width.toFloat(), size.height.toFloat())
                val scene = controller.settings.activeScene ?: return@awaitEachGesture
                val hit = hitTest(controller, scene.layers, state.selected, frame, down.position, 8.dp.toPx())
                if (hit != null) state.selected = hit.id
                // Fingers next to a source can still pinch the selected one.
                val start = hit ?: scene.layers.firstOrNull { it.id == state.selected && it.visible && !it.locked }
                val startRect = start?.let { controller.picture.layerRect(it) }

                var pan = Offset.Zero
                var zoom = 1f
                var moved = false
                var pinched = false
                while (true) {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.count { it.pressed }
                    if (fingers == 0) break
                    if (fingers >= 2) pinched = true
                    // A single finger moves only the source it is on.
                    if (hit != null || fingers >= 2) pan += event.calculatePan()
                    zoom *= event.calculateZoom()
                    if (start == null || startRect == null) continue
                    if (!moved) {
                        if (pan.getDistance() < viewConfiguration.touchSlop && zoom in 0.95f..1.05f) continue
                        moved = true
                        state.record(controller)
                    }
                    change(controller, start, startRect, pan.x / frame.width, pan.y / frame.height, zoom)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
                // A tap beside every source goes back to the list.
                if (hit == null && !moved && !pinched) state.selected = null
            }
        },
    ) {
        controller.picture.layoutVersion // redraw when a layer's shape changes
        val scene = controller.settings.activeScene ?: return@Canvas
        val layer = scene.layers.firstOrNull { it.id == state.selected && it.visible } ?: return@Canvas
        val rect = controller.picture.layerRect(layer) ?: return@Canvas
        val frame = frameIn(controller, size.width, size.height)
        drawRect(
            color = if (layer.locked) Color(0xFFFFC107) else Color(0xFFFF5252),
            topLeft = Offset(frame.left + rect.left * frame.width, frame.top + rect.top * frame.height),
            size = Size(rect.width() * frame.width, rect.height() * frame.height),
            style = Stroke(2.dp.toPx()),
        )
    }
}

/** Where the stream's picture lies inside the preview: centred, with bars where the shapes differ. */
private fun frameIn(controller: StreamController, width: Float, height: Float): Rect {
    val aspect = controller.settings.resolution.width.toFloat() / controller.settings.resolution.height
    val w = minOf(width, height * aspect)
    val h = w / aspect
    return Rect(Offset((width - w) / 2, (height - h) / 2), Size(w, h))
}

/**
 * The source under the finger: the selected one if it is there, else the front one. Sources that fill nearly the
 * whole picture (alert pages) only count when nothing smaller is under the finger.
 */
private fun hitTest(
    controller: StreamController,
    layers: List<SceneLayer>,
    selected: String?,
    frame: Rect,
    at: Offset,
    slack: Float,
): SceneLayer? {
    val x = (at.x - frame.left) / frame.width
    val y = (at.y - frame.top) / frame.height
    val dx = slack / frame.width
    val dy = slack / frame.height
    val under = layers.asReversed().filter { layer ->
        if (!layer.visible || layer.locked) return@filter false
        val r = controller.picture.layerRect(layer) ?: return@filter false
        x >= r.left - dx && x <= r.right + dx && y >= r.top - dy && y <= r.bottom + dy
    }
    fun fillsPicture(layer: SceneLayer) = controller.picture.layerRect(layer)!!.let { it.width() * it.height() > 0.8f }
    return under.firstOrNull { it.id == selected }
        ?: under.firstOrNull { !fillsPicture(it) }
        ?: under.firstOrNull()
}

/** Moves by [panX], [panY] (fractions of the frame) and resizes by [zoom] around the middle, from where it began. */
private fun change(controller: StreamController, start: SceneLayer, rect: RectF, panX: Float, panY: Float, zoom: Float) {
    val scene = controller.settings.activeScene ?: return
    val now = scene.layers.firstOrNull { it.id == start.id } ?: return
    val size = (start.size * zoom).coerceIn(5f, 100f)
    val scale = size / start.size
    val x = (rect.centerX() + panX - rect.width() * scale / 2) * 100f
    val y = (rect.centerY() + panY - rect.height() * scale / 2) * 100f
    val changed = now.copy(x = x.coerceIn(0f, 100f), y = y.coerceIn(0f, 100f), size = size)
    if (changed != now) controller.saveScene(scene.copy(layers = scene.layers.map { if (it.id == now.id) changed else it }))
}
