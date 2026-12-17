package com.deeper.gamedesk.update

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The checks that stand between a downloaded file and the package installer. */
@RunWith(RobolectricTestRunner::class)
class ApkVerifierTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val trustedSigner = "a".repeat(64)
    private val trusted = TrustedApp("com.deeper.gamedesk", installedVersionCode = 10, signerSha256 = trustedSigner)
    private val bytes = ByteArray(2_048) { (it * 31).toByte() }

    private fun apk(content: ByteArray = bytes): File =
        tmp.newFile().also { it.writeBytes(content) }

    private fun info(
        file: File = apk(),
        sha: String? = ApkVerifier.sha256Hex(file),
        size: Long? = file.length(),
        code: Int = 11,
        cert: String? = null,
    ) = UpdateInfo("1.1.0", code, "https://example.invalid/a.apk", sha, size, cert)

    private fun identity(
        pkg: String = "com.deeper.gamedesk",
        code: Long = 11,
        signers: Set<String> = setOf(trustedSigner),
    ) = ApkInspector { ApkIdentity(pkg, code, signers) }

    private fun verifier(inspector: ApkInspector = identity()) = ApkVerifier(inspector, trusted)

    @Test
    fun aMatchingFileIsAccepted() {
        val file = apk()
        assertNull(verifier().verify(file, info(file)))
    }

    @Test
    fun uppercaseHashInTheMetadataIsStillAccepted() {
        val file = apk()
        assertNull(verifier().verify(file, info(file, sha = ApkVerifier.sha256Hex(file).uppercase())))
    }

    @Test
    fun wrongSizeIsIncomplete() {
        val file = apk()
        assertEquals(DownloadFailure.INCOMPLETE, verifier().verify(file, info(file, size = file.length() + 1)))
        assertEquals(DownloadFailure.INCOMPLETE, verifier().verify(file, info(file, size = file.length() - 1)))
    }

    @Test
    fun wrongHashIsCorrupt() {
        val file = apk()
        assertEquals(
            DownloadFailure.CORRUPT,
            verifier().verify(file, info(file, sha = "0".repeat(64))),
        )
    }

    @Test
    fun aSingleFlippedByteIsCaughtEvenWhenTheSizeMatches() {
        val original = apk()
        val published = info(original)
        val tampered = bytes.copyOf().also { it[100] = (it[100] + 1).toByte() }
        assertEquals(DownloadFailure.CORRUPT, verifier().verify(apk(tampered), published))
    }

    @Test
    fun missingOrMalformedHashOrSizeCannotBeVerifiedAndIsRefused() {
        val file = apk()
        assertEquals(DownloadFailure.UNVERIFIABLE, verifier().verify(file, info(file, sha = null)))
        assertEquals(DownloadFailure.UNVERIFIABLE, verifier().verify(file, info(file, sha = "not-a-hash")))
        assertEquals(DownloadFailure.UNVERIFIABLE, verifier().verify(file, info(file, size = null)))
        assertEquals(DownloadFailure.UNVERIFIABLE, verifier().verify(file, info(file, size = 0)))
    }

    @Test
    fun anUnparsablePackageIsRejected() {
        val file = apk()
        assertEquals(DownloadFailure.CORRUPT, verifier(ApkInspector { null }).verify(file, info(file)))
    }

    @Test
    fun anotherPackageNameIsUntrusted() {
        val file = apk()
        assertEquals(
            DownloadFailure.UNTRUSTED,
            verifier(identity(pkg = "com.evil.app")).verify(file, info(file)),
        )
    }

    @Test
    fun aDifferentSigningKeyIsUntrusted() {
        val file = apk()
        assertEquals(
            DownloadFailure.UNTRUSTED,
            verifier(identity(signers = setOf("b".repeat(64)))).verify(file, info(file)),
        )
        // Signed by our key AND another one is not "exactly our key" either.
        assertEquals(
            DownloadFailure.UNTRUSTED,
            verifier(identity(signers = setOf(trustedSigner, "b".repeat(64)))).verify(file, info(file)),
        )
    }

    @Test
    fun versionMismatchAndDowngradeAreUntrusted() {
        val file = apk()
        // The file's own versionCode differs from what latest.json announced.
        assertEquals(DownloadFailure.UNTRUSTED, verifier(identity(code = 12)).verify(file, info(file, code = 11)))
        // Announced and real agree, but neither is newer than the installed build (10).
        assertEquals(DownloadFailure.UNTRUSTED, verifier(identity(code = 10)).verify(file, info(file, code = 10)))
        assertEquals(DownloadFailure.UNTRUSTED, verifier(identity(code = 9)).verify(file, info(file, code = 9)))
    }

    @Test
    fun theMetadataCertificateMustAgreeWithTheInstalledOne() {
        val file = apk()
        assertNull(verifier().verify(file, info(file, cert = trustedSigner.uppercase())))
        assertEquals(
            DownloadFailure.UNTRUSTED,
            verifier().verify(file, info(file, cert = "c".repeat(64))),
        )
    }

    @Test
    fun aMissingFileIsIncomplete() {
        val file = apk()
        val published = info(file)
        file.delete()
        assertEquals(DownloadFailure.INCOMPLETE, verifier().verify(file, published))
    }

    @Test
    fun latestJsonParsingKeepsTheSigningCertificate() {
        val parsed = UpdateJson.parse(
            """{"versionName":"1.1.0","versionCode":11,"apkUrl":"https://x/a.apk",
               "sha256":"${"d".repeat(64)}","sizeBytes":2048,"signingCertSha256":"${"e".repeat(64)}"}""",
        )!!
        assertEquals("e".repeat(64), parsed.signingCertSha256)
        assertEquals(2048L, parsed.sizeBytes)
    }
}
