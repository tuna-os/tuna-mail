package org.tunaos.mail.backend.tuta

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import com.fsck.k9.mail.SenderCheck
import org.junit.Test

class TutaSenderCheckTest {
    private fun headerFor(authStatus: Int? = null, encryptionAuthStatus: Int? = null, envelopeSender: String? = null) =
        TutaMime.fullMessage(
            TutaBackendTest.message(
                TutaBackendTest.mail("m1").copy(
                    authStatus = authStatus,
                    encryptionAuthStatus = encryptionAuthStatus,
                    envelopeSender = envelopeSender,
                ),
            ),
        ).getHeader(SenderCheck.TUTA_HEADER).toList()

    @Test
    fun `hard fail, invalid From and missing From leave the sender unconfirmed`() {
        for (status in listOf(1, 3, 4)) {
            assertThat(headerFor(authStatus = status)).isEqualTo(listOf("sender-unconfirmed"))
        }
    }

    @Test
    fun `a soft fail is the milder finding`() {
        assertThat(headerFor(authStatus = 2)).isEqualTo(listOf("sender-doubtful"))
    }

    @Test
    fun `an encryption that does not confirm the sender yields the header`() {
        assertThat(headerFor(encryptionAuthStatus = 2)).isEqualTo(listOf("encryption-unconfirmed"))
        assertThat(headerFor(encryptionAuthStatus = 5)).isEqualTo(listOf("encryption-unconfirmed"))
    }

    @Test
    fun `an envelope sender is carried`() {
        assertThat(headerFor(envelopeSender = "relay@example.org")).isEqualTo(listOf("envelope=relay@example.org"))
    }

    @Test
    fun `a clean or unknown result yields no header`() {
        assertThat(headerFor()).isEmpty()
        assertThat(headerFor(authStatus = 0, encryptionAuthStatus = 0)).isEmpty()
    }
}
