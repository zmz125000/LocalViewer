package com.hippo.ehviewer.ui.music

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbDirectProcessorTest {
    @Test
    fun paddingPreservesEverySigned16BitSample() {
        val input = ByteBuffer.allocate(65536 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in -32768..32767) input.putShort(sample.toShort())
        val floats = ByteBuffer.allocate(65536 * 4).order(ByteOrder.LITTLE_ENDIAN)
        input.rewind()
        pcm16ToFloat(input, floats)
        floats.flip()
        for (sample in -32768..32767) assertEquals(sample.toFloat(), floats.float * 32768f, 0f)
        for (bytes in 3..4) {
            input.rewind()
            val output = ByteBuffer.allocate(65536 * bytes).order(ByteOrder.LITTLE_ENDIAN)
            widenPcm16(input, output, bytes)
            output.flip()
            for (sample in -32768..32767) {
                repeat(bytes - 2) { assertEquals(0, output.get().toInt()) }
                assertEquals(sample, output.short.toInt())
            }
        }
    }
}
