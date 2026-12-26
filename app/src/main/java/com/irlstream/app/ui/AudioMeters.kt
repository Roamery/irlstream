package com.irlstream.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.irlstream.app.StreamController
import com.irlstream.app.audio.LevelMeter
import kotlinx.coroutines.delay
import kotlin.math.log10
import kotlin.math.max

/** Meters show -60..0 dBFS. Green up to -18, yellow to -6, red above (as in OBS). */
private const val FLOOR_DB = -60f
private const val YELLOW_DB = -18f
private const val RED_DB = -6f
private val Green = Color(0xFF4CAF50)
private val Yellow = Color(0xFFFFC107)
private val Red = Color(0xFFF44336)

private class MeterSource(val key: String, val label: String, val meter: LevelMeter, val onAir: Boolean)

/**
 * One row per audio source (phone mic, then each connected camera), each with a left and right bar.
 * The source on air is marked with a red dot. Tap to show only the source on air.
 */
@Composable
fun AudioMeters(controller: StreamController, modifier: Modifier = Modifier) {
    var compact by rememberSaveable { mutableStateOf(false) }
    val onAirId = controller.audioOnAirId
    val all = buildList {
        add(MeterSource("mic", "MIC", controller.mic.levels, onAirId == null))
        for (slot in controller.cameras.slots) {
            if (!slot.connected && slot.id != onAirId) continue
            add(MeterSource(slot.id, shortLabel(slot.camera.name), slot.pipeline.levels, slot.id == onAirId))
        }
    }
    val shown = if (compact) all.filter { it.onAir } else all
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x88000000))
            .clickable { compact = !compact }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (source in shown) {
            androidx.compose.runtime.key(source.key) { MeterRow(source, controller.muted) }
        }
    }
}

@Composable
private fun MeterRow(source: MeterSource, muted: Boolean) {
    // Displayed level and peak hold per channel, in dB; updated every frame without recomposing the screen.
    val level = remember { floatArrayOf(FLOOR_DB, FLOOR_DB) }
    val peak = remember { floatArrayOf(FLOOR_DB, FLOOR_DB) }
    val peakAge = remember { floatArrayOf(0f, 0f) }
    var frame by remember { mutableStateOf(0L) }
    var active by remember { mutableStateOf(false) }
    LaunchedEffect(source.meter) {
        var last = 0L
        var settled = false
        while (true) {
            // About 30 times a second is plenty; on every screen refresh it would keep the phone drawing for nothing.
            delay(30)
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                val raw = source.meter.take()
                active = raw != null
                for (ch in 0..1) {
                    val db = raw?.let { toDb(it[ch]) } ?: FLOOR_DB
                    // Fast attack, fall back 24 dB per second.
                    level[ch] = max(db, level[ch] - 24f * dt).coerceAtLeast(FLOOR_DB)
                    if (db >= peak[ch]) {
                        peak[ch] = db
                        peakAge[ch] = 0f
                    } else {
                        peakAge[ch] += dt
                        if (peakAge[ch] > 1.5f) peak[ch] = max(FLOOR_DB, peak[ch] - 20f * dt)
                    }
                }
                // Silent and settled: nothing to redraw.
                if (active || level.any { it > FLOOR_DB } || peak.any { it > FLOOR_DB } || !settled) frame = now
                settled = !active && level.all { it <= FLOOR_DB } && peak.all { it <= FLOOR_DB }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(if (source.onAir) Red else Color.Transparent))
        Spacer(Modifier.width(4.dp))
        Text(
            source.label,
            color = if (source.onAir) Color.White else Color(0xFFBBBBBB),
            fontSize = 9.sp,
            lineHeight = 10.sp,
            fontWeight = if (source.onAir) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(46.dp),
        )
        Canvas(Modifier.width(96.dp).height(11.dp)) {
            frame // redraw every frame
            val barH = (size.height - 3.dp.toPx()) / 2
            for (ch in 0..1) {
                val top = ch * (barH + 3.dp.toPx())
                drawRect(Color(0x33FFFFFF), Offset(0f, top), Size(size.width, barH))
                if (!active) continue
                val fill = frac(level[ch]) * size.width
                val dim = if (muted) 0.35f else 1f
                val segments = listOf(
                    0f to frac(YELLOW_DB) to Green,
                    frac(YELLOW_DB) to frac(RED_DB) to Yellow,
                    frac(RED_DB) to 1f to Red,
                )
                for ((range, color) in segments) {
                    val start = range.first * size.width
                    val end = minOf(range.second * size.width, fill)
                    if (end > start) drawRect(color.copy(alpha = dim), Offset(start, top), Size(end - start, barH))
                }
                if (peak[ch] > FLOOR_DB) {
                    val x = (frac(peak[ch]) * size.width).coerceIn(0f, size.width - 2.dp.toPx())
                    val color = when {
                        peak[ch] >= RED_DB -> Red
                        peak[ch] >= YELLOW_DB -> Yellow
                        else -> Color.White
                    }
                    drawRect(color, Offset(x, top), Size(2.dp.toPx(), barH))
                }
            }
        }
    }
}

private fun toDb(amplitude: Float): Float = if (amplitude <= 0f) FLOOR_DB else (20f * log10(amplitude)).coerceIn(FLOOR_DB, 0f)

private fun frac(db: Float): Float = ((db - FLOOR_DB) / -FLOOR_DB).coerceIn(0f, 1f)

/** Camera names often differ only at the end (OsmoAction4-9126, OsmoAction4-E7DA), so long ones keep their end. */
private fun shortLabel(name: String): String {
    val n = name.trim().ifEmpty { return "CAM" }
    return if (n.length <= 7) n else "…" + n.takeLast(5)
}
