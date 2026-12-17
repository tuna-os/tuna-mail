package com.fsck.k9.mail

import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import com.fsck.k9.mail.SenderCheck.Finding
import com.fsck.k9.mail.internet.BinaryTempFileBody
import com.fsck.k9.mail.internet.MimeMessage
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.junit.Test
import java.io.File

class SenderCheckTest {
    @Before
    fun setUp() {
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")))
    }

    @Test
    fun `nothing to say encodes to null`() {
        assertThat(SenderCheck.encode(emptyList())).isNull()
    }

    @Test
    fun `findings and envelope sender round trip`() {
        val value = SenderCheck.encode(listOf(Finding.SENDER_UNCONFIRMED, Finding.PHISHING), "a@b.example")!!
        val message = parse("${SenderCheck.TUTA_HEADER}: $value")

        val result = SenderCheck.of(message, "tuta")

        assertThat(result.findings).containsExactlyInAnyOrder(Finding.SENDER_UNCONFIRMED, Finding.PHISHING)
        assertThat(result.envelopeSender).isEqualTo("a@b.example")
    }

    @Test
    fun `a message without the header is empty`() {
        assertThat(SenderCheck.of(parse("X-Other: phishing"), "tuta").isEmpty).isEqualTo(true)
    }

    @Test
    fun `other server types ignore forged headers`() {
        val message = parse(
            "${SenderCheck.PROTON_HEADER}: phishing\r\n" +
                "${SenderCheck.TUTA_HEADER}: phishing; envelope=x@y.example",
        )

        val result = SenderCheck.of(message, "imap")

        assertThat(result.isEmpty).isEqualTo(true)
    }

    @Test
    fun `proton ignores the tuta header`() {
        val message = parse("${SenderCheck.TUTA_HEADER}: phishing")

        val result = SenderCheck.of(message, "proton")

        assertThat(result.isEmpty).isEqualTo(true)
    }

    @Test
    fun `tuta ignores the proton header`() {
        val message = parse("${SenderCheck.PROTON_HEADER}: phishing")

        val result = SenderCheck.of(message, "tuta")

        assertThat(result.isEmpty).isEqualTo(true)
    }

    private fun parse(header: String): MimeMessage {
        val text = "From: a@example.com\r\n$header\r\n\r\nbody\r\n"
        return MimeMessage.parseMimeMessage(text.byteInputStream(), false, TestLogger())
    }
}
