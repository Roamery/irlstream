package com.irlstream.app

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder

/** Owns the stream controller, so the stream and cameras outlive the screen (see [StreamService]). */
class IrlStreamApp : Application(), SingletonImageLoader.Factory {
    val controller: StreamController by lazy { StreamController(this) }

    /** Chat emotes: animated GIF and WebP (Android 9+ decodes both natively). */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
            }
            .build()
}