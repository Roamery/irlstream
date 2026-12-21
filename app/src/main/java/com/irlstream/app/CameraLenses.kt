package com.irlstream.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One physical back lens behind the phone's logical (auto-switching) back camera. */
data class Lens(val id: String, val zoom: Float) {
    val label: String
        get() {
            // Telephoto lenses are marketed in whole steps (Pixel's ≈4.7x tele is "5x").
            val rounded = if (zoom >= 2f) zoom.roundToInt().toFloat() else (zoom * 10).roundToInt() / 10f
            return if (rounded % 1f == 0f) "${rounded.toInt()}x" else "${rounded}x"
        }
}

object CameraLenses {
    /**
     * Lists the physical lenses of the first back camera, widest first, one entry per distinct lens
     * (Pixels list each sensor twice, e.g. binned and full-resolution, with the same focal length).
     * Zoom is relative to the main lens, from field of view (focal length over sensor diagonal).
     */
    fun backLenses(context: Context): List<Lens> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return try {
            val logicalId = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: return emptyList()
            val physicalIds = manager.getCameraCharacteristics(logicalId).physicalCameraIds
            if (physicalIds.size < 2) return emptyList()

            data class Raw(val id: String, val focal: Float, val fovFactor: Float, val supports1080: Boolean)
            val raws = physicalIds.mapNotNull { id ->
                val c = manager.getCameraCharacteristics(id)
                if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) return@mapNotNull null
                val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return@mapNotNull null
                val size = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@mapNotNull null
                val diag = sqrt(size.width * size.width + size.height * size.height)
                val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
                Raw(id, focal, focal / diag, sizes.any { it.width == 1920 && it.height == 1080 })
            }
            // One per distinct lens: prefer an id that offers 1080p output, then the lowest id.
            val distinct = raws.groupBy { (it.focal * 10).roundToInt() }.values.map { group ->
                group.sortedWith(compareBy<Raw>({ !it.supports1080 }, { it.id.toIntOrNull() ?: Int.MAX_VALUE })).first()
            }.sortedBy { it.fovFactor }
            if (distinct.size < 2) return emptyList()
            // Main lens: the one closest to a ~24 mm equivalent field of view (factor ≈ 24/43.3).
            val main = distinct.minBy { kotlin.math.abs(it.fovFactor - 0.554f) }
            distinct.map { Lens(it.id, it.fovFactor / main.fovFactor) }.also {
                Log.i("lenses", "back logical=$logicalId lenses=$it all=$raws")
            }
        } catch (e: Exception) {
            Log.w("lenses", "Cannot list lenses", e)
            emptyList()
        }
    }

    /** The lens closest to 1x. */
    fun mainLens(lenses: List<Lens>): Lens? = lenses.minByOrNull { kotlin.math.abs(it.zoom - 1f) }
}
