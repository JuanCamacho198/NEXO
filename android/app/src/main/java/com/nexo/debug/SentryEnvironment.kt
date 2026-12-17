package com.nexo.debug

import android.os.Build

object SentryEnvironment {
    fun resolve(
        isDebug: Boolean,
        isEmulator: Boolean,
    ): String =
        when {
            isDebug -> "development"
            isEmulator -> "emulator"
            else -> "production"
        }

    fun isEmulator(): Boolean =
        Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.startsWith("unknown") ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu") ||
            Build.MODEL.contains("Emulator") ||
            Build.MODEL.contains("Android SDK built for") ||
            Build.PRODUCT.contains("sdk_gphone") ||
            Build.PRODUCT.contains("emulator")
}
