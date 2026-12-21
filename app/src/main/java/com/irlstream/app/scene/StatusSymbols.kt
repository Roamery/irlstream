package com.irlstream.app.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.PathParser

/**
 * Pictures shown to viewers in place of plain black (video blacked out) or on top of the picture (mic muted).
 * Same symbols as the app's buttons: Material "videocam off" and "mic off", 24x24 path data.
 */
object StatusSymbols {
    private const val VIDEOCAM_OFF =
        "M21,6.5l-4,4V7c0,-0.55 -0.45,-1 -1,-1H9.82L21,17.18V6.5zM3.27,2L2,3.27 4.73,6H4c-0.55,0 -1,0.45 -1,1v10" +
            "c0,0.55 0.45,1 1,1h12c0.21,0 0.39,-0.08 0.54,-0.18L19.73,21 21,19.73 3.27,2z"
    private const val MIC_OFF =
        "M19,11h-1.7c0,0.74 -0.16,1.43 -0.43,2.05l1.23,1.23c0.56,-0.98 0.9,-2.09 0.9,-3.28zM14.98,11.17" +
            "c0,-0.06 0.02,-0.11 0.02,-0.17L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v0.18l5.98,5.99zM4.27,3L3,4.27" +
            "l6.01,6.01L9.01,11c0,1.66 1.33,3 2.99,3 0.22,0 0.44,-0.03 0.65,-0.08l1.66,1.66c-0.71,0.33 -1.5,0.52 " +
            "-2.31,0.52 -2.76,0 -5.3,-2.1 -5.3,-5.1L5,11c0,3.41 2.72,6.23 6,6.72L11,21h2v-3.28c0.91,-0.13 1.77," +
            "-0.45 2.54,-0.9L19.73,21 21,19.73 4.27,3z"

    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }

    private fun Canvas.drawSymbol(pathData: String, left: Float, top: Float, size: Float, paint: Paint = white) {
        val path = Path(PathParser.createPathFromPathData(pathData))
        path.transform(Matrix().apply { setScale(size / 24f, size / 24f); postTranslate(left, top) })
        drawPath(path, paint)
    }

    /** Full frame, black, with the blackout symbol in the middle (and the muted mic next to it when [muted]). */
    fun blackout(width: Int, height: Int, muted: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)
        val size = height * 0.22f
        val gap = size * 0.35f
        val count = if (muted) 2 else 1
        var left = (width - (count * size + (count - 1) * gap)) / 2f
        val top = (height - size) / 2f
        canvas.drawSymbol(VIDEOCAM_OFF, left, top, size)
        if (muted) {
            left += size + gap
            canvas.drawSymbol(MIC_OFF, left, top, size)
        }
        return bitmap
    }

    /** A square badge: muted mic, white on a dark red circle, for the corner of the picture. */
    fun mutedBadge(size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 183, 28, 28) }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, circle)
        val icon = size * 0.62f
        canvas.drawSymbol(MIC_OFF, (size - icon) / 2f, (size - icon) / 2f, icon)
        return bitmap
    }
}
