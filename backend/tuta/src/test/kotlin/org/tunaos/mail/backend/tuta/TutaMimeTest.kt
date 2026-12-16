package org.tunaos.mail.backend.tuta

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.fsck.k9.mail.Message.RecipientType
import com.fsck.k9.mail.Multipart
import com.fsck.k9.mail.internet.BinaryTempFileBody
import com.fsck.k9.mail.internet.MessageExtractor
import com.fsck.k9.mail.internet.MimeUtility
import java.io.File
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.junit.Test
import org.tunaos.tuta.Address
import org.tunaos.tuta.Attachment
import org.tunaos.tuta.Message

class TutaMimeTest {
    private val logger = TestLogger()
    private val messageExtractor = MessageExtractor(logger)

    @Before
    fun setUp() {
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")))
    }

    @Test
    fun `a mail without attachments is a single HTML part`() {
        val header = TutaBackendTest.mail("m1").copy(subject = "Grüße")
        val message = TutaMime.fullMessage(TutaBackendTest.message(header, html = "<p>Hallo</p>"))

        assertThat(message.subject).isEqualTo("Grüße")
        assertThat(message.messageId).isEqualTo("<m1@example.com>")
        assertThat(message.from.single().address).isEqualTo("bob@example.com")
        assertThat(message.from.single().personal).isEqualTo("Bob")
        assertThat(message.getRecipients(RecipientType.TO).map { it.address }).containsExactly("alice@tuta.com")
        assertThat(message.sentDate.time).isEqualTo(1_700_000_000_000)
        assertThat(message.mimeType).isEqualTo("text/html")
        assertThat(messageExtractor.getTextFromPart(message)).isEqualTo("<p>Hallo</p>")
    }

    @Test
    fun `attachments and inline images get their own parts`() {
        val message = TutaMime.fullMessage(
            TutaBackendTest.message(
                TutaBackendTest.mail("m1", hasAttachments = true),
                html = "<img src=\"cid:logo\">",
                attachments = listOf(
                    Attachment(name = "logo.png", mimeType = "image/png", cid = "logo", data = "iVBORw=="),
                    Attachment(name = "Bericht ä.pdf", mimeType = "application/pdf", data = "JVBERi0="),
                ),
            ),
        )

        assertThat(message.mimeType).isEqualTo("multipart/mixed")
        val mixed = message.body as Multipart
        assertThat(mixed.bodyParts.map { it.mimeType }).containsExactly("multipart/related", "application/pdf")

        val related = mixed.bodyParts[0].body as Multipart
        assertThat(related.bodyParts.map { it.mimeType }).containsExactly("text/html", "image/png")
        assertThat(related.bodyParts[1].contentId).isEqualTo("logo")

        val pdf = mixed.bodyParts[1]
        assertThat(MimeUtility.decodeBody(pdf.body, logger).use { it.readBytes().decodeToString() }).isEqualTo("%PDF-")
        assertThat(pdf.disposition!!.contains("attachment")).isEqualTo(true)
    }

    @Test
    fun `threading headers are carried over from the original header block`() {
        val message = TutaMime.fullMessage(
            TutaBackendTest.message(
                TutaBackendTest.mail("m1"),
                headers =
                "Received: from x\r\nIN-REPLY-TO: <parent@example.com>\r\nReferences: <root@example.com>\r\n" +
                    "\t<parent@example.com>\r\nSubject: ignored\r\n",
            ),
        )

        assertThat(message.getHeader("In-Reply-To").toList()).containsExactly("<parent@example.com>")
        assertThat(message.references.toList()).containsExactly("<root@example.com> <parent@example.com>")
        assertThat(message.getHeader("Received").toList()).isEmpty()
    }

    @Test
    fun `a line break in the subject does not start another header`() {
        val header = TutaBackendTest.mail("m1").copy(subject = "Hi\r\nX-Injected: yes")

        val message = TutaMime.fullMessage(TutaBackendTest.message(header, html = "<p>Hallo</p>"))

        assertThat(message.subject).isEqualTo("Hi X-Injected: yes")
        assertThat(message.getHeader("X-Injected").toList()).isEmpty()
    }

    @Test
    fun `a line break in the subject does not end the header block`() {
        val header = TutaBackendTest.mail("m1").copy(subject = "Hi\r\n\r\nNot the body")

        val message = TutaMime.fullMessage(TutaBackendTest.message(header, html = "<p>Hallo</p>"))

        assertThat(message.mimeType).isEqualTo("text/html")
        assertThat(messageExtractor.getTextFromPart(message)).isEqualTo("<p>Hallo</p>")
    }

    @Test
    fun `a line break in an address does not start another header`() {
        val message = TutaMime.fullMessage(
            TutaBackendTest.message(TutaBackendTest.mail("m1")).copy(
                replyTo = listOf(Address(name = "", address = "carol@example.com\r\nX-Injected: yes")),
            ),
        )

        assertThat(message.getHeader("X-Injected").toList()).isEmpty()
        assertThat(message.subject).isEqualTo("Subject m1")
    }

    @Test
    fun `a line break in a sender's name does not end the header block`() {
        val header = TutaBackendTest.mail("m1").copy(
            sender = Address(name = "Bob\r\n\r\nNot the body", address = "bob@example.com"),
        )

        val message = TutaMime.fullMessage(TutaBackendTest.message(header, html = "<p>Hallo</p>"))

        assertThat(message.from.single().personal).isEqualTo("Bob Not the body")
        assertThat(message.subject).isEqualTo("Subject m1")
        assertThat(message.mimeType).isEqualTo("text/html")
        assertThat(messageExtractor.getTextFromPart(message)).isEqualTo("<p>Hallo</p>")
    }

    @Test
    fun `a line break in a recipient's name does not end the header block`() {
        val message = TutaMime.fullMessage(
            TutaBackendTest.message(TutaBackendTest.mail("m1"), html = "<p>Hallo</p>").copy(
                to = listOf(Address(name = "Alice\r\n\r\nNot the body", address = "alice@tuta.com")),
            ),
        )

        assertThat(message.getRecipients(RecipientType.TO).map { it.address }).containsExactly("alice@tuta.com")
        assertThat(message.subject).isEqualTo("Subject m1")
        assertThat(messageExtractor.getTextFromPart(message)).isEqualTo("<p>Hallo</p>")
    }

    @Test
    fun `a line break in a sender's name does not cut an envelope short`() {
        val header = TutaBackendTest.mail("m1").copy(
            sender = Address(name = "Bob\r\n\r\nNot the body", address = "bob@example.com"),
        )

        val message = TutaMime.envelope(header)

        assertThat(message.subject).isEqualTo("Subject m1")
        assertThat(message.getRecipients(RecipientType.TO).map { it.address }).containsExactly("alice@tuta.com")
    }

    @Test
    fun `a line break in an attachment's type or content id does not start another header`() {
        val message = TutaMime.fullMessage(
            TutaBackendTest.message(
                TutaBackendTest.mail("m1", hasAttachments = true),
                html = "<img src=\"cid:logo\">",
                attachments = listOf(
                    Attachment(
                        name = "logo.png",
                        mimeType = "image/png",
                        cid = "logo\r\nX-Injected: yes",
                        data = "iVBORw==",
                    ),
                    Attachment(name = "a.pdf", mimeType = "application/pdf\r\nX-Injected: yes", data = "JVBERi0="),
                ),
            ),
        )

        val mixed = message.body as Multipart
        val related = mixed.bodyParts[0].body as Multipart
        assertThat(related.bodyParts[1].getHeader("X-Injected").toList()).isEmpty()
        assertThat(mixed.bodyParts[1].getHeader("X-Injected").toList()).isEmpty()
        assertThat(mixed.bodyParts.map { it.mimeType }).containsExactly("multipart/related", "application/octet-stream")
    }

    @Test
    fun `a hostile value in any field that reaches a header neither adds a header nor ends the header block`() {
        val hostile = "x\r\n\r\nX-Injected: 1"
        val hostileAddress = Address(name = hostile, address = "carol@example.com$hostile")
        // Every string field of Message, MailHeader, Address and Attachment that is written into a header, one by one.
        val cases: Map<String, Pair<String, (Message) -> Message>> = mapOf(
            "subject" to ("x X-Injected: 1" to { m: Message -> m.copy(header = m.header.copy(subject = hostile)) }),
            "messageId" to ("Subject m1" to { m -> m.copy(header = m.header.copy(messageId = hostile)) }),
            "sender" to ("Subject m1" to { m -> m.copy(header = m.header.copy(sender = hostileAddress)) }),
            "to" to ("Subject m1" to { m -> m.copy(to = listOf(hostileAddress)) }),
            "cc" to ("Subject m1" to { m -> m.copy(cc = listOf(hostileAddress)) }),
            "replyTo" to ("Subject m1" to { m -> m.copy(replyTo = listOf(hostileAddress)) }),
            "attachment mimeType" to ("Subject m1" to { m -> m.withAttachment(0) { it.copy(mimeType = hostile) } }),
            "attachment name" to ("Subject m1" to { m -> m.withAttachment(0) { it.copy(name = hostile) } }),
            "attachment cid" to ("Subject m1" to { m -> m.withAttachment(1) { it.copy(cid = hostile) } }),
        )

        for ((field, case) in cases) {
            val (expectedSubject, hostileMessage) = case
            val base = TutaBackendTest.message(
                TutaBackendTest.mail("m1", hasAttachments = true),
                html = "<img src=\"cid:logo\">",
                attachments = listOf(
                    Attachment(name = "a.pdf", mimeType = "application/pdf", data = "JVBERi0="),
                    Attachment(name = "logo.png", mimeType = "image/png", cid = "logo", data = "iVBORw=="),
                ),
            )

            val message = TutaMime.fullMessage(hostileMessage(base))

            assertThat(message.getHeader("X-Injected").toList(), "$field: top-level header").isEmpty()
            assertThat(message.subject, "$field: subject").isEqualTo(expectedSubject)
            assertThat(message.mimeType, "$field: mime type").isEqualTo("multipart/mixed")
            val mixed = message.body as Multipart
            assertThat(mixed.bodyParts.size, "$field: parts").isEqualTo(2)
            mixed.bodyParts.forEach { assertThat(it.getHeader("X-Injected").toList(), "$field: part header").isEmpty() }
            val related = mixed.bodyParts[0].body as Multipart
            assertThat(related.bodyParts[0].mimeType, "$field: body part").isEqualTo("text/html")
            related.bodyParts.forEach {
                assertThat(it.getHeader("X-Injected").toList(), "$field: inline header").isEmpty()
            }
        }
    }

    private fun Message.withAttachment(index: Int, change: (Attachment) -> Attachment) =
        copy(attachments = attachments.mapIndexed { i, a -> if (i == index) change(a) else a })

    @Test
    fun `the header guard keeps a fold and turns every other line break into a space`() {
        with(TutaMime) {
            assertThat("a,\r\n b".asHeaderValue()).isEqualTo("a,\r\n b")
            assertThat("x\r\nX-Injected: 1".asHeaderValue()).isEqualTo("x X-Injected: 1")
            assertThat("x\r\n".asHeaderValue()).isEqualTo("x ")
            assertThat("x\r\n \r\n".asHeaderValue()).isEqualTo("x   ")
        }
    }

    @Test
    fun `the header guard leaves no line break that starts a header or ends the header block`() {
        // Every value of up to five of these pieces. No caller hands the guard a line break today, and the guard
        // must not depend on that.
        val pieces = listOf("\r\n", "\r", "\n", " ", "\t", "x", "X-Injected: 1")
        val values = generateSequence(listOf("")) { shorter -> shorter.flatMap { value -> pieces.map { value + it } } }
            .take(6)
            .flatten()

        for (value in values) {
            val name = value.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
            // The header's own CRLF ends the text, so the last element is empty and is left out.
            val lines = with(TutaMime) { "Subject: ${value.asHeaderValue()}\r\n" }.split("\r\n").dropLast(1)

            assertThat(lines.none { '\r' in it || '\n' in it }, "$name: no lone CR or LF").isTrue()
            // A line after the first is a fold: it starts with a blank and has text, so it is not a header of its
            // own and not the empty line that ends the header block.
            assertThat(lines.drop(1).all { it.isNotBlank() && it[0] in " \t" }, "$name: folds only").isTrue()
        }
    }

    @Test
    fun `an envelope has the headers and no body`() {
        val message = TutaMime.envelope(TutaBackendTest.mail("m1", hasAttachments = true))

        assertThat(message.subject).isEqualTo("Subject m1")
        assertThat(message.getRecipients(RecipientType.TO).map { it.address }).containsExactly("alice@tuta.com")
        assertThat(message.getRecipients(RecipientType.CC).toList()).containsExactly()
    }

    @Test
    fun `a draft has no Message-ID`() {
        val header = TutaBackendTest.mail("d1").copy(messageId = null)

        val message = TutaMime.fullMessage(TutaBackendTest.message(header))

        assertThat(message.messageId).isNull()
    }

    @Test
    fun `a sender without a name is a bare address`() {
        val header = TutaBackendTest.mail("m1").copy(sender = Address(name = "", address = "noreply@example.com"))

        val message = TutaMime.fullMessage(TutaBackendTest.message(header))

        assertThat(message.from.single().personal).isNull()
    }
}
