package com.hippo.ehviewer.smb

import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbReadRecoveryTest {
    @Test
    fun staleSessionsAndTimeoutsAreRecoverable() {
        assertTrue(isSmbReadFailure(IOException("SMB session disconnected")))
        assertTrue(isSmbReadFailure(IOException("request", TimeoutException())))
        assertTrue(isSmbReadFailure(SocketTimeoutException()))
        assertTrue(isSmbReadFailure(SMBApiException(0xC0000203L, SMB2MessageCommandCode.SMB2_READ, "deleted", null)))
        assertFalse(isSmbReadFailure(SMBApiException(0xC0000022L, SMB2MessageCommandCode.SMB2_READ, "denied", null)))
        assertFalse(isSmbReadFailure(IllegalStateException("File has already been closed")))
    }

    @Test
    fun connectTimeoutDoesNotReplayPoolOrPage() = runBlocking {
        for (timeout in listOf(TimeoutException(), SocketTimeoutException())) {
            val error = IOException("open", classifySmbConnectError(IOException("transport", timeout)))
            assertTrue(isSmbTransientConnectFailure(error))
            assertFalse(canRetrySmbRead(error))
            assertTrue(canRetrySmbRead(IOException("read", timeout)))
            var attempts = 0
            val result = runCatching {
                retrySmbPage {
                    attempts++
                    throw error
                }
            }
            assertSame(error, result.exceptionOrNull())
            assertEquals(1, attempts)
        }
    }

    @Test
    fun retriesWithFreshOutput() = runBlocking {
        var attempts = 0
        val result = retrySmbPage {
            val sink = StringBuilder()
            sink.append("page")
            if (++attempts == 1) throw SocketTimeoutException()
            sink.append(" complete").toString()
        }
        assertEquals("page complete", result)
        assertEquals(2, attempts)
    }

    @Test
    fun retryIsBoundedAndRespectsCancellationAndLocalFailures() = runBlocking {
        for (failure in listOf(SocketTimeoutException(), CancellationException(), IOException("disk full"))) {
            var count = 0
            val error = runCatching {
                retrySmbPage {
                    count++
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, error)
            assertEquals(if (failure is SocketTimeoutException) 2 else 1, count)
        }
    }
}
