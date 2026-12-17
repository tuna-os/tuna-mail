package org.tunaos.mail.backend.proton

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import com.fsck.k9.mail.SenderCheck
import org.junit.Test

class ProtonSenderCheckTest {
    private fun message(checks: List<String>, mimeExtra: String = ""): List<String> {
        val header = FakeProtonApi.header("m1", listOf(ProtonFolderIds.INBOX), 0L).copy(senderChecks = checks)
        val mime = mimeExtra + FakeProtonApi.mimeOf(header)
        return header.toMimeMessage(mime.toByteArray()).getHeader(SenderCheck.PROTON_HEADER).toList()
    }

    @Test
    fun `a phishing flag yields the header`() {
        assertThat(message(listOf("phishing_auto"))).isEqualTo(listOf("phishing"))
        assertThat(message(listOf("phishing_manual"))).isEqualTo(listOf("phishing"))
    }

    @Test
    fun `ham_manual overrules a phishing flag`() {
        assertThat(message(listOf("phishing_auto", "ham_manual"))).isEmpty()
    }

    @Test
    fun `dmarc_fail yields the header`() {
        assertThat(message(listOf("dmarc_fail"))).isEqualTo(listOf("sender-unconfirmed"))
    }

    @Test
    fun `spf or dkim failure with dmarc_pass is no warning`() {
        assertThat(message(listOf("spf_fail", "dkim_fail", "dmarc_pass"))).isEmpty()
    }

    @Test
    fun `a forged copy of the header is removed and a clean result yields no warning`() {
        val forged = "${SenderCheck.PROTON_HEADER}: phishing\r\n${SenderCheck.TUTA_HEADER}: envelope=x@evil.example\r\n"

        assertThat(message(listOf("dmarc_pass"), forged)).isEmpty()
    }

    @Test
    fun `a forged copy does not survive next to the real header`() {
        val forged = "${SenderCheck.PROTON_HEADER}: encryption-unconfirmed\r\n"

        assertThat(message(listOf("dmarc_fail"), forged)).isEqualTo(listOf("sender-unconfirmed"))
    }
}
