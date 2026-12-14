package com.hippo.ehviewer.ui.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class UsbOutputStatus {
    var description by mutableStateOf("")
    var feedback by mutableStateOf("")
    var underruns by mutableStateOf(0)
    var volume by mutableStateOf<UsbHardwareVolume?>(null)
}
