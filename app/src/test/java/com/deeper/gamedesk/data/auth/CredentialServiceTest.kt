package com.deeper.gamedesk.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PBKDF2 credential verifiers: salted, versioned, never plaintext. Pure JVM, no Android. */
class CredentialServiceTest {

    private val service = CredentialService(iterations = 1_000)

    @Test
    fun defaultIterationsMeetTheMinimum() {
        assertTrue(CredentialService.DEFAULT_ITERATIONS >= 210_000)
    }

    @Test
    fun saltIsAtLeast16BytesAndHashIs256Bit() {
        val material = service.create("123456")
        assertTrue(material.salt.size >= 16)
        assertEquals(32, material.hash.size)
        assertEquals(CredentialService.CURRENT_VERSION, material.version)
    }

    @Test
    fun samePasscodeGetsDifferentSaltsAndHashes() {
        val first = service.create("123456")
        val second = service.create("123456")
        assertFalse(first.salt.contentEquals(second.salt))
        assertFalse(first.hash.contentEquals(second.hash))
    }

    @Test
    fun correctPasscodeVerifiesAndWrongIsRejected() {
        val material = service.create("987654")
        assertTrue(service.verify("987654", material.salt, material.hash, material.version))
        assertFalse(service.verify("987655", material.salt, material.hash, material.version))
        assertFalse(service.verify("", material.salt, material.hash, material.version))
    }

    @Test
    fun arabicIndicDigitsVerifyAgainstLatinPasscode() {
        val material = service.create("123456")
        assertTrue(service.verify("١٢٣٤٥٦", material.salt, material.hash, material.version))
    }

    @Test
    fun passcodeFormatRequiresSixDigits() {
        assertTrue(service.isValidPasscode("123456"))
        assertTrue(service.isValidPasscode("1234567890"))
        assertFalse(service.isValidPasscode("12345"))
        assertFalse(service.isValidPasscode("12345a"))
        assertFalse(service.isValidPasscode(""))
        assertFalse(service.isValidPasscode("12 3456"))
    }

    @Test
    fun resetMaterialInvalidatesTheOldPasscode() {
        val old = service.create("111111")
        val reset = service.create("222222")
        assertFalse(service.verify("111111", reset.salt, reset.hash, reset.version))
        assertTrue(service.verify("222222", reset.salt, reset.hash, reset.version))
        assertFalse(old.salt.contentEquals(reset.salt))
    }

    @Test
    fun noCredentialVersionNeverVerifies() {
        // Imported staff: version 0, empty salt/hash. Nothing signs them in.
        assertFalse(
            service.verify(
                "123456", ByteArray(0), ByteArray(0), CredentialService.NO_CREDENTIAL_VERSION,
            ),
        )
        val material = service.create("123456")
        assertFalse(
            service.verify(
                "123456", material.salt, material.hash, CredentialService.NO_CREDENTIAL_VERSION,
            ),
        )
    }

    @Test
    fun unknownFutureVersionNeverVerifies() {
        val material = service.create("123456")
        assertFalse(service.verify("123456", material.salt, material.hash, 99))
    }
}
