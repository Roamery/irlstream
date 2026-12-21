package com.irlstream.app.scene

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageSizeTest {
    @Test
    fun smallPicturesStayAsTheyAre() {
        assertEquals(1, imageSampleSize(800, 600))
        assertEquals(1, imageSampleSize(1920, 1080))
        assertEquals(1, imageSampleSize(3000, 2000))
    }

    @Test
    fun largePhotosKeepAtLeastTheStreamsWidth() {
        assertEquals(2, imageSampleSize(4080, 3072))
        assertEquals(4, imageSampleSize(8160, 6144))
    }

    @Test
    fun unreadablePicturesAreNoProblem() = assertEquals(1, imageSampleSize(-1, -1))
}
