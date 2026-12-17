package com.deeper.gamedesk.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

/** The real [ApkInspector]: asks PackageManager to parse the archive and read its signers. */
class PackageApkInspector(private val context: Context) : ApkInspector {

    @Suppress("DEPRECATION")
    override fun inspect(apk: File): ApkIdentity? = try {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)?.let(::identityOf)
    } catch (e: Exception) {
        null
    }

    companion object {
        /** This app as installed: the package, version and signing certificate an update must match. */
        @Suppress("DEPRECATION")
        fun trustedApp(context: Context): TrustedApp? = try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val info = context.packageManager.getPackageInfo(context.packageName, flags)
            val signer = signersOf(info).singleOrNull()
            if (signer == null) null else TrustedApp(info.packageName, versionCodeOf(info), signer)
        } catch (e: Exception) {
            null
        }

        private fun identityOf(info: PackageInfo): ApkIdentity? {
            val signers = signersOf(info)
            if (signers.isEmpty()) return null
            return ApkIdentity(info.packageName, versionCodeOf(info), signers)
        }

        @Suppress("DEPRECATION")
        private fun signersOf(info: PackageInfo): Set<String> {
            val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signing = info.signingInfo ?: return emptySet()
                // The certificates the package is signed with now, not its rotation history.
                if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory.takeLast(1).toTypedArray()
            } else {
                info.signatures ?: return emptySet()
            }
            return certs.map { sha256Hex(it.toByteArray()) }.toSet()
        }

        @Suppress("DEPRECATION")
        private fun versionCodeOf(info: PackageInfo): Long =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
