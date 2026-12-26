package com.hippo.ehviewer.webdav

import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import java.io.EOFException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaReadTest {
    @Test
    fun committedBytesNeedAnExactContinuationWithTheSameValidator() {
        val read = MediaRead()
        read.sends++
        read.validate("file", 0, null, null, 200, null, 100, "\"a\"", null)
        read.committed = 40
        assertTrue(read.canReplay)
        assertTrue(runCatching { read.checkComplete() }.exceptionOrNull() is EOFException)
        fun rejected(range: String?, tag: String = "\"a\"", length: Long = 60) {
            val failure = runCatching {
                read.validate("file", 40, null, null, if (range == null) 200 else 206, range, length, tag, null)
            }.exceptionOrNull()
            assertTrue(failure is RemoteRangeNotSupportedException)
        }
        rejected(null)
        rejected("bytes 41-99/100")
        rejected("bytes 40-98/100")
        rejected("bytes 40-100/101", length = 61)
        rejected("bytes 40-99/100", "\"changed\"")
        read.sends++
        read.validate("file", 40, null, null, 206, "bytes 40-99/100", 60, "\"a\"", "identity")
        assertFalse(read.canReplay)
        read.committed = 100
        read.checkComplete()
    }

    @Test
    fun weakOrAbsentValidatorAllowsOnlyUncommittedRetry() {
        for (tag in listOf(null, "W/\"weak\"")) {
            val read = MediaRead()
            read.sends++
            read.validate("file", 0, 9, 100, 206, "bytes 0-9/100", 10, tag, null)
            assertTrue(read.canReplay)
            read.committed = 1
            assertFalse(read.canReplay)
        }
    }
}
