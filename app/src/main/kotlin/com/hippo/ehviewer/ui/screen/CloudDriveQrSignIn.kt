package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.alist.CloudDriveAuthorization
import com.hippo.ehviewer.alist.CloudDriveQrStatus
import com.hippo.ehviewer.alist.authorizeCloudDrive
import com.hippo.ehviewer.ui.main.encodeQrBitmap
import kotlinx.coroutines.CancellationException

@Composable
internal fun CloudDriveQrSignIn(
    authorization: CloudDriveAuthorization,
    authorized: Boolean,
    onAuthorized: (String) -> Unit,
) {
    var attempt by remember(authorization) { mutableIntStateOf(0) }
    var qr by remember(authorization, attempt) { mutableStateOf<ImageBitmap?>(null) }
    var status by remember(authorization, attempt) { mutableStateOf(CloudDriveQrStatus.Waiting) }
    LaunchedEffect(authorization, attempt, authorized) {
        if (authorized) return@LaunchedEffect
        try {
            authorizeCloudDrive(
                authorization,
                onQr = { qr = encodeQrBitmap(it).asImageBitmap() },
                onStatus = { status = it },
            )?.let(onAuthorized)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            status = CloudDriveQrStatus.Failed
        }
    }

    val message = when {
        authorized -> R.string.alist_qr_authorized
        status == CloudDriveQrStatus.Failed -> R.string.alist_qr_failed
        status == CloudDriveQrStatus.Expired -> R.string.alist_qr_expired
        status == CloudDriveQrStatus.Scanned -> R.string.alist_qr_confirm
        qr != null -> R.string.alist_qr_scan
        else -> null
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (message) {
            null -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            R.string.alist_qr_scan, R.string.alist_qr_confirm -> {
                qr?.let { bitmap ->
                    Image(bitmap, contentDescription = null, modifier = Modifier.size(200.dp))
                }
                Text(stringResource(message))
            }
            else -> {
                Text(stringResource(message))
                if (!authorized) {
                    TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.alist_retry)) }
                }
            }
        }
    }
}
