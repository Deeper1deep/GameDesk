package com.deeper.gamedesk.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** What a downloaded APK says about itself, read from the file by Android's package parser. */
data class ApkIdentity(
    val packageName: String,
    val versionCode: Long,
    /** SHA-256 (lower-case hex) of every certificate the APK is signed with. */
    val signerSha256: Set<String>,
)

/** Reads an [ApkIdentity] from an APK file, or null when it is not a parsable, signed package. */
fun interface ApkInspector {
    fun inspect(apk: File): ApkIdentity?
}

/** The identity an update must keep: this app's package, its installed version and signing key. */
data class TrustedApp(
    val packageName: String,
    val installedVersionCode: Long,
    val signerSha256: String,
)

/**
 * Decides whether a downloaded APK may be handed to the package installer. Every check must pass;
 * the first failure is returned and the caller deletes the file:
 *
 * 1. latest.json must publish both `sizeBytes` and a SHA-256 — a release that cannot be checked is
 *    refused, never waved through;
 * 2. the file size equals `sizeBytes` (catches truncated and padded downloads);
 * 3. the file's SHA-256 equals the published hash;
 * 4. the file parses as a package with this app's package name;
 * 5. its versionCode is the published one and is higher than the installed one (no downgrade, no
 *    replay of an old build under a new name);
 * 6. it is signed by exactly the certificate this app is installed with, and by the certificate
 *    latest.json names when it names one.
 *
 * This is an early, friendlier refusal on top of Android's own check, which still runs when the
 * installer opens and is never weakened: a build signed by another key fails there too.
 */
class ApkVerifier(
    private val inspector: ApkInspector,
    private val trusted: TrustedApp,
) {
    /** Null when [file] is acceptable, otherwise the reason it is not. */
    fun verify(file: File, info: UpdateInfo): DownloadFailure? {
        val expectedHash = info.sha256?.trim()?.lowercase()
        val expectedSize = info.sizeBytes
        if (expectedHash == null || !HEX_64.matches(expectedHash) || expectedSize == null || expectedSize <= 0L) {
            return DownloadFailure.UNVERIFIABLE
        }
        if (!file.isFile || file.length() != expectedSize) return DownloadFailure.INCOMPLETE
        val actualHash = try {
            sha256Hex(file)
        } catch (io: IOException) {
            return DownloadFailure.STORAGE
        }
        if (!constantTimeEquals(actualHash, expectedHash)) return DownloadFailure.CORRUPT

        val identity = inspector.inspect(file) ?: return DownloadFailure.CORRUPT
        if (identity.packageName != trusted.packageName) return DownloadFailure.UNTRUSTED
        if (identity.versionCode != info.versionCode.toLong() ||
            identity.versionCode <= trusted.installedVersionCode
        ) {
            return DownloadFailure.UNTRUSTED
        }
        val trustedSigner = trusted.signerSha256.lowercase()
        if (identity.signerSha256.map { it.lowercase() }.toSet() != setOf(trustedSigner)) {
            return DownloadFailure.UNTRUSTED
        }
        val published = info.signingCertSha256?.trim()?.lowercase()
        if (published != null && published != trustedSigner) return DownloadFailure.UNTRUSTED
        return null
    }

    companion object {
        private val HEX_64 = Regex("[0-9a-f]{64}")

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        private fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}
