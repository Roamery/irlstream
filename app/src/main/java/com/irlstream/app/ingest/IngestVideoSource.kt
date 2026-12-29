package com.irlstream.app.ingest

import android.graphics.SurfaceTexture
import android.view.Surface
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * RootEncoder video source fed by the RTMP ingest: the decoder renders straight into the stream's
 * OpenGL input texture, so preview, re-encoding and any future overlays work as with the phone camera.
 * [onSurface] gets that Surface (or null when the source stops); the owner decides which camera renders into it.
 * [release] must return only once no decoder renders into the Surface any more: the next source (the phone
 * camera) connects to the same SurfaceTexture right after [stop], and a SurfaceTexture takes one producer.
 */
class IngestVideoSource(
    private val onSurface: (Surface?) -> Unit,
    private val release: (Surface) -> Unit,
) : VideoSource() {
    private var surface: Surface? = null
    private var running = false

    override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean = true

    override fun start(surfaceTexture: SurfaceTexture) {
        surfaceTexture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
        val s = Surface(surfaceTexture)
        surface = s
        onSurface(s)
        running = true
    }

    override fun stop() {
        running = false
        surface?.let { release(it) }
        onSurface(null)
        surface?.release()
        surface = null
    }

    override fun release() {}

    override fun isRunning(): Boolean = running

    override fun getOrientationConfig(): OrientationConfig = OrientationConfig(null, null, OrientationForced.LANDSCAPE)
}

object LocalAddresses {
    /** IPv4 addresses a camera on the same Wi-Fi or on the phone's hotspot can reach, with interface names. */
    fun ipv4(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif ->
                nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nif.name to it.hostAddress.orEmpty() }
            }
            .filter { (name, _) -> !name.startsWith("rmnet") && !name.startsWith("ccmni") && !name.startsWith("dummy") && !name.startsWith("tun") && !name.startsWith("v4-") }
    }.getOrDefault(emptyList())
}
