package org.tunaos.mail.backend.tuta

import com.fsck.k9.mail.Address
import com.fsck.k9.mail.SenderCheck
import com.fsck.k9.mail.internet.MimeHeaderEncoder
import com.fsck.k9.mail.internet.MimeMessage
import com.fsck.k9.mail.internet.MimeParameterEncoder
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.io.encoding.Base64
import net.thunderbird.legacy.logging.Log
import org.tunaos.tuta.Attachment
import org.tunaos.tuta.MailHeader
import org.tunaos.tuta.Message
import org.tunaos.tuta.Address as TutaAddress

/**
 * Turns Tuta's decrypted mails into MIME messages for the app's store.
 *
 * Tuta hands out a mail's parts (the HTML body, the addresses, the attachments) rather than the message as received,
 * so the message is rebuilt from them as `multipart/mixed` (attachments) around `multipart/related` (inline images)
 * around the `text/html` body, and parsed with the app's own MIME parser. Threading headers (`In-Reply-To`,
 * `References`) are carried over from the original header block when the mail came from outside Tuta.
 *
 * Between Tuta accounts the subject, the addresses with their names and an attachment's type and content id are
 * whatever the sender's client encrypted, so [appendHeader] puts every value on one line: a line break in it must not
 * start a header of the sender's choosing or end the header block. Call sites may still use [singleLine] to shape a
 * value (for example before encoding it).
 */
internal object TutaMime {
    private const val CRLF = "\r\n"
    private const val BASE64_LINE_LENGTH = 76
    private val THREADING_HEADERS = listOf("In-Reply-To", "References")
    private val CONTROL_CHARACTERS = Regex("\\p{Cntrl}+")
    private val HEADER_VALUE_BREAKS = Regex("(\r\n)(?=[ \t]+[^ \t\\p{Cntrl}])|\\p{Cntrl}+")

    /** The complete message. */
    fun fullMessage(message: Message): MimeMessage {
        val text = StringBuilder()
        text.appendHeaders(
            header = message.header,
            to = message.to,
            cc = message.cc,
            replyTo = message.replyTo,
            originalHeaders = message.headers,
        )
        // Only an opened mail has the server's result; a listing leaves `authStatus` empty.
        senderCheckValue(message.header)?.let { text.appendHeader(SenderCheck.TUTA_HEADER, it) }
        text.append("MIME-Version: 1.0").append(CRLF)
        text.appendBody(message)
        return parse(text.toString())
    }

    /** The message's headers only, for a mail listed but not downloaded yet. */
    fun envelope(header: MailHeader): MimeMessage {
        val text = StringBuilder()
        text.appendHeaders(
            header = header,
            to = listOfNotNull(header.recipient),
            cc = emptyList(),
            replyTo = emptyList(),
            originalHeaders = "",
        )
        text.append(CRLF)
        return parse(text.toString())
    }

    private fun parse(text: String): MimeMessage {
        return MimeMessage.parseMimeMessage(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), false, Log)
    }

    private fun StringBuilder.appendHeaders(
        header: MailHeader,
        to: List<TutaAddress>,
        cc: List<TutaAddress>,
        replyTo: List<TutaAddress>,
        originalHeaders: String,
    ) {
        header.messageId?.let { appendHeader("Message-ID", "<${it.singleLine().trim('<', '>')}>") }
        appendHeader("Date", rfc2822Date(header.dateMs))
        appendHeader("From", header.sender.encoded())
        appendAddressHeader("To", to)
        appendAddressHeader("Cc", cc)
        appendAddressHeader("Reply-To", replyTo)
        appendHeader("Subject", MimeHeaderEncoder.encode("Subject", header.subject.singleLine()))
        for ((name, value) in threadingHeaders(originalHeaders)) {
            appendHeader(name, value)
        }
        // A draft opens in the composer as confidential as it was saved.
        appendHeader(TUTA_CONFIDENTIAL_HEADER, confidentialHeaderValue(header.confidential))
    }

    /**
     * What Tuta said about the sender: `authStatus` 1 (hard fail), 3 (invalid From) and 4 (missing From) leave the
     * sender unconfirmed, 2 (soft fail) is the milder case; `encryptionAuthStatus` 2 (key is not the sender's) and 5
     * (RSA although the sender has TutaCrypt keys) mean the encryption does not confirm the sender.
     */
    internal fun senderCheckValue(header: MailHeader): String? {
        val findings = buildList {
            when (header.authStatus) {
                1, 3, 4 -> add(SenderCheck.Finding.SENDER_UNCONFIRMED)
                2 -> add(SenderCheck.Finding.SENDER_DOUBTFUL)
            }
            when (header.encryptionAuthStatus) {
                2, 5 -> add(SenderCheck.Finding.ENCRYPTION_UNCONFIRMED)
            }
        }
        return SenderCheck.encode(findings, header.envelopeSender)
    }

    private fun StringBuilder.appendHeader(name: String, value: String) {
        append(name).append(": ").append(value.asHeaderValue()).append(CRLF)
    }

    /**
     * Every value written by [appendHeader] stays one header: a line break or other control character in it, as a
     * sender can put there, becomes a space. A fold (`CRLF`, then spaces or tabs, then text) written on purpose
     * stays. The fold is the first group of the pattern: a `CRLF` with no blank and text after it is a run of control
     * characters like any other, and the matched text alone does not tell the two apart.
     */
    internal fun String.asHeaderValue(): String = HEADER_VALUE_BREAKS.replace(this) { match ->
        if (match.groups[1] != null) CRLF else " "
    }

    private fun StringBuilder.appendAddressHeader(name: String, addresses: List<TutaAddress>) {
        if (addresses.isEmpty()) return
        appendHeader(name, addresses.joinToString(",$CRLF ") { it.encoded() })
    }

    /**
     * The name goes on one line as well: a name of plain words and line breaks is written as it is, not encoded, so
     * an empty line in it would end the header block.
     */
    private fun TutaAddress.encoded(): String =
        Address(address.singleLine(), name.singleLine().ifBlank { null }).toEncodedString()

    /** The value with every run of line breaks and other control characters turned into one space. */
    private fun String.singleLine(): String = replace(CONTROL_CHARACTERS, " ").trim()

    private fun rfc2822Date(dateMs: Long): String =
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date(dateMs))

    /** `In-Reply-To` and `References` from a raw header block, unfolded. */
    private fun threadingHeaders(headers: String): List<Pair<String, String>> {
        val unfolded = headers.replace(Regex("\r?\n[ \t]+"), " ")
        return unfolded.lineSequence()
            .mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) return@mapNotNull null
                val name = line.substring(0, colon).trim()
                val canonical = THREADING_HEADERS.firstOrNull { it.equals(name, ignoreCase = true) }
                canonical?.let { it to line.substring(colon + 1).trim() }
            }
            .filter { (_, value) -> value.isNotEmpty() }
            .distinctBy { (name, _) -> name }
            .toList()
    }

    private fun StringBuilder.appendBody(message: Message) {
        val (inline, attached) = message.attachments.partition { !it.cid.isNullOrBlank() }
        if (attached.isEmpty()) {
            appendRelated(message.html, inline)
            return
        }

        val boundary = newBoundary()
        appendHeader("Content-Type", "multipart/mixed; boundary=\"$boundary\"")
        append(CRLF)
        append("--").append(boundary).append(CRLF)
        appendRelated(message.html, inline)
        for (attachment in attached) {
            append(CRLF).append("--").append(boundary).append(CRLF)
            appendAttachment(attachment, disposition = "attachment")
        }
        append(CRLF).append("--").append(boundary).append("--").append(CRLF)
    }

    private fun StringBuilder.appendRelated(html: String, inline: List<Attachment>) {
        if (inline.isEmpty()) {
            appendHtml(html)
            return
        }

        val boundary = newBoundary()
        appendHeader("Content-Type", "multipart/related; boundary=\"$boundary\"; type=\"text/html\"")
        append(CRLF)
        append("--").append(boundary).append(CRLF)
        appendHtml(html)
        for (attachment in inline) {
            append(CRLF).append("--").append(boundary).append(CRLF)
            appendAttachment(attachment, disposition = "inline")
        }
        append(CRLF).append("--").append(boundary).append("--").append(CRLF)
    }

    private fun StringBuilder.appendHtml(html: String) {
        appendHeader("Content-Type", "text/html; charset=utf-8")
        appendHeader("Content-Transfer-Encoding", "base64")
        append(CRLF)
        appendBase64Lines(Base64.encode(html.toByteArray(Charsets.UTF_8)))
    }

    private fun StringBuilder.appendAttachment(attachment: Attachment, disposition: String) {
        val mimeType = attachment.mimeType?.takeIf { it.contains('/') && it.none(Char::isISOControl) }
            ?: "application/octet-stream"
        appendHeader("Content-Type", MimeParameterEncoder.encode(mimeType, mapOf("name" to attachment.name)))
        appendHeader("Content-Transfer-Encoding", "base64")
        appendHeader(
            "Content-Disposition",
            MimeParameterEncoder.encode(disposition, mapOf("filename" to attachment.name)),
        )
        attachment.cid?.singleLine()?.takeIf { it.isNotEmpty() }?.let {
            appendHeader("Content-ID", "<${it.trim('<', '>')}>")
        }
        append(CRLF)
        appendBase64Lines(attachment.data.filterNot { it.isWhitespace() })
    }

    private fun StringBuilder.appendBase64Lines(base64: String) {
        base64.chunked(BASE64_LINE_LENGTH).forEach { append(it).append(CRLF) }
    }

    private fun newBoundary() = "----=_TunaMail_${UUID.randomUUID()}"
}
