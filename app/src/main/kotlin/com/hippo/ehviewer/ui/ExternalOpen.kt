package com.hippo.ehviewer.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

private fun Context.externalOpenTargets() = listOf(
    ComponentName(this, OpenMediaActivity::class.java),
    ComponentName(this, OpenVideoActivity::class.java),
    ComponentName(this, "com.hippo.ehviewer.ui.OpenArchiveTarget"),
)

internal var Context.externalOpen: Boolean
    get() = externalOpenTargets().all {
        packageManager.getComponentEnabledSetting(it) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }
    set(enabled) {
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val targets = externalOpenTargets()
        if (Build.VERSION.SDK_INT >= 33) {
            packageManager.setComponentEnabledSettings(
                targets.map { PackageManager.ComponentEnabledSetting(it, state, PackageManager.DONT_KILL_APP) },
            )
        } else {
            targets.forEach { packageManager.setComponentEnabledSetting(it, state, PackageManager.DONT_KILL_APP) }
        }
    }
