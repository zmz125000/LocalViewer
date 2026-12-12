package com.hippo.ehviewer.alist

import com.ehviewer.core.util.logcat

/**
 * JNI bridge to the embedded OpenList v4 Go server (`libopenlist_jni.so`).
 *
 * Only bundled for `arm64-v8a` on the `openlist` branch. On ABIs or unit-test
 * environments where the native library is absent, [isAvailable] is false and
 * methods degrade safely without crashing.
 */
object AlistJni {
    val isAvailable: Boolean by lazy {
        runCatching {
            System.loadLibrary("openlist_jni")
            true
        }.onFailure {
            logcat("AlistJni") { "libopenlist_jni.so not available: ${it.message}" }
        }.getOrDefault(false)
    }

    @JvmStatic
    external fun start(dataDir: String, host: String, port: Int, adminPassword: String, storageKey: String): String

    @JvmStatic
    external fun stop(): String

    @JvmStatic
    external fun isRunning(): Boolean

    @JvmStatic
    external fun getPort(): Int

    @JvmStatic
    external fun getVersion(): String
}
