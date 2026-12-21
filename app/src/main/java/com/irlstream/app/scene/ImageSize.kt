package com.irlstream.app.scene

/**
 * How far to scale a picture down while loading it (a power of two, for BitmapFactory): it keeps at least 1920
 * pixels across, or stays as it is when it is smaller, and gets no taller than 4096 where that is possible.
 */
fun imageSampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (width / (sample * 2) >= 1920 || height / sample > 4096) sample *= 2
    return sample
}
