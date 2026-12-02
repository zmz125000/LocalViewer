package com.hippo.ehviewer.image

import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeOomDetectionTest {
    @Test
    fun detectsImageDecoderGetPixelsOutOfMemory() {
        val error = IOException("getPixels failed with error out of memory")
        assertTrue(error.isDecodeOutOfMemory())
    }

    @Test
    fun detectsWrappedOutOfMemoryError() {
        val error = RuntimeException("coil decode", OutOfMemoryError("native allocation failed"))
        assertTrue(error.isDecodeOutOfMemory())
    }

    @Test
    fun detectsArtFailedToAllocate() {
        val error = RuntimeException(
            "Failed to allocate a 33554448 byte allocation with 19524544 free bytes",
        )
        assertTrue(error.isDecodeOutOfMemory())
    }

    @Test
    fun ignoresNonMemoryDecodeErrors() {
        assertFalse(IOException("getPixels failed with error incomplete input").isDecodeOutOfMemory())
        assertFalse(IllegalStateException("SMB page 0 not downloaded").isDecodeOutOfMemory())
    }

    @Test
    fun handlesSelfReferentialCauseCycle() {
        val a = RuntimeException("other error")
        val b = RuntimeException("wrapper", a)
        a.initCause(b)
        assertFalse(a.isDecodeOutOfMemory())
    }
}
