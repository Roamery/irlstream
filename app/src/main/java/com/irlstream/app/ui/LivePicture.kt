package com.irlstream.app.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.irlstream.app.StreamController

/**
 * The phone camera as it is now, without the sync delay, so framing still feels direct while the big preview
 * (and the stream) show the picture delayed to match the external cameras. Phone screen only.
 */
@Composable
fun LivePicture(controller: StreamController, modifier: Modifier) {
    val sync = controller.sync
    DisposableEffect(Unit) { onDispose { sync.monitorSurface = null } }
    Box(
        modifier
            .size(width = 208.dp, height = 117.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, Color(0xAAFFFFFF), RoundedCornerShape(8.dp))
            .background(Color.Black),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    setZOrderMediaOverlay(true)
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            sync.monitorSurface = holder.surface
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            sync.monitorSurface = null
                        }
                    })
                }
            },
        )
        Text(
            "LIVE · no delay",
            color = Color.White,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0x99000000))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}
