package com.nexo.asr.contract

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.security.MessageDigest

object AsrPluginContract {
    const val PLUGIN_PACKAGE = "com.nexo.asr.plugin"
    const val HOST_PACKAGE = "com.nexo"
    const val ACTION_BIND_ASR = "com.nexo.asr.ACTION_TRANSCRIBE"
    const val PROTOCOL_VERSION = 1
    const val ENGINE_PARAKEET = "parakeet"
    const val ENGINE_TINYASR = "tinyasr"
}

/**
 * Verifies that two Android packages share at least one signing certificate SHA-256 digest.
 *
 * Uses `signingCertificateHistory` / `apkContentsSigners` on API 28+ (`PackageManager.GET_SIGNING_CERTIFICATES`)
 * and falls back to `PackageInfo.signatures` on API 26-27.
 */
object SigningCertVerifier {
    fun getSigningCertSha256Set(
        packageManager: PackageManager,
        packageName: String,
    ): Set<String> {
        val signatures = getPackageSignatures(packageManager, packageName)
        if (signatures.isEmpty()) return emptySet()
        return signatures.mapTo(mutableSetOf()) { sha256Hex(it.toByteArray()) }
    }

    fun haveMatchingSignature(
        packageManager: PackageManager,
        packageA: String,
        packageB: String,
    ): Boolean {
        val certsA = getSigningCertSha256Set(packageManager, packageA)
        if (certsA.isEmpty()) return false
        val certsB = getSigningCertSha256Set(packageManager, packageB)
        if (certsB.isEmpty()) return false
        return certsA.any { it in certsB }
    }

    fun isCallerAllowed(
        context: Context,
        callingUid: Int,
        allowedPackage: String = AsrPluginContract.HOST_PACKAGE,
    ): Boolean {
        val pm = context.packageManager
        val callerPackages = pm.getPackagesForUid(callingUid) ?: return false
        if (allowedPackage !in callerPackages) return false
        return haveMatchingSignature(pm, context.packageName, allowedPackage)
    }

    fun verifyPeerSignature(
        context: Context,
        peerPackage: String,
    ): Boolean = haveMatchingSignature(context.packageManager, context.packageName, peerPackage)

    @Suppress("DEPRECATION")
    private fun getPackageSignatures(
        packageManager: PackageManager,
        packageName: String,
    ): List<Signature> =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val flags = PackageManager.GET_SIGNING_CERTIFICATES
                val info =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        packageManager.getPackageInfo(
                            packageName,
                            PackageManager.PackageInfoFlags.of(flags.toLong()),
                        )
                    } else {
                        packageManager.getPackageInfo(packageName, flags)
                    }
                val signingInfo = info.signingInfo ?: return emptyList()
                val certs =
                    if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory ?: signingInfo.apkContentsSigners
                    }
                certs?.toList().orEmpty()
            } else {
                val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                info.signatures?.toList().orEmpty()
            }
        } catch (_: PackageManager.NameNotFoundException) {
            emptyList()
        }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hexChars = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hexChars[i * 2] = alphabet[v ushr 4]
            hexChars[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(hexChars)
    }
}
