package com.ehviewer.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(
            packageName = InstrumentationRegistry.getArguments().getString("targetAppId")
                ?: throw Exception("targetAppId not passed as instrumentation runner arg"),
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()

            // Wait for main bottom navigation (Library)
            device.wait(Until.hasObject(By.text("Library")), 10_000)

            // Warm up Library overflow menu & Music switch
            device.findObject(By.desc("Library view"))?.let {
                it.click()
                device.waitForIdle()
                device.pressBack()
            }
            device.findObject(By.text("Library"))?.click()
            device.waitForIdle()
            device.findObject(By.text("Library"))?.click()
            device.waitForIdle()

            // Browse tab
            device.findObject(By.text("Browse"))?.click()
            device.waitForIdle()
            device.findObject(By.scrollable(true))?.fling(Direction.DOWN)

            // History tab
            device.findObject(By.text("History"))?.click()
            device.waitForIdle()
            device.findObject(By.scrollable(true))?.fling(Direction.DOWN)

            // Settings tab + General / Privacy preference screens
            device.findObject(By.text("Settings"))?.click()
            device.waitForIdle()
            if (device.wait(Until.hasObject(By.text("General")), 5_000)) {
                device.findObject(By.text("General"))?.click()
                device.waitForIdle()
                device.findObject(By.scrollable(true))?.fling(Direction.DOWN)
                device.pressBack()
                device.waitForIdle()
            }
            if (device.wait(Until.hasObject(By.text("Privacy")), 5_000)) {
                device.findObject(By.text("Privacy"))?.click()
                device.waitForIdle()
                device.findObject(By.scrollable(true))?.fling(Direction.DOWN)
                device.pressBack()
                device.waitForIdle()
            }

            // Return to Library
            device.findObject(By.text("Library"))?.click()
            device.waitForIdle()
        }
    }
}
