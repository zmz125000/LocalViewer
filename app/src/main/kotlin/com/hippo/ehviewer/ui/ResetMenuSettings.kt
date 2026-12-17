package com.hippo.ehviewer.ui

import android.app.AlertDialog
import android.content.Context
import com.hippo.ehviewer.R

internal fun Context.confirmMenuReset(reset: () -> Unit) {
    AlertDialog.Builder(this)
        .setMessage(R.string.reset_menu_settings_confirm)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.reset_menu_settings) { _, _ -> reset() }
        .show()
}
