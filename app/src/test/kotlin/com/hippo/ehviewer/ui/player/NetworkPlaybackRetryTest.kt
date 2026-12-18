package com.hippo.ehviewer.ui.player

import androidx.media3.common.PlaybackException
import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPlaybackRetryTest {
    @Test
    fun retriesDroppedConnectionsAndGenericStreamReadErrors() {
        assertTrue(retryableNetworkFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException("readAt failed")))
        assertTrue(retryableNetworkFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, SocketTimeoutException()))
        assertTrue(retryableNetworkFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null))
    }

    @Test
    fun rejectsPermanentErrorsEvenWhenWrapped() {
        for (cause in listOf(FileNotFoundException(), RemoteRangeNotSupportedException(), SecurityException())) {
            assertFalse(retryableNetworkFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException(cause)))
        }
        assertFalse(retryableNetworkFailure(PlaybackException.ERROR_CODE_DECODING_FAILED, null))
        assertFalse(retryableNetworkFailure(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, null))
    }
}
