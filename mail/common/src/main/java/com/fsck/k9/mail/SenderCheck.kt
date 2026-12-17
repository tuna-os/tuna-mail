package com.fsck.k9.mail

/**
 * What a mail service said about who sent a mail, as the backends carry it to the message view.
 *
 * A backend writes it into one header of its own ([PROTON_HEADER], [TUTA_HEADER]) on the message it stores. The value
 * is a list of [Finding] names separated by `;`, and, for Tuta, an `envelope=` entry with the address that submitted
 * the mail. Only the backend writes these headers: Proton removes any copy a mail arrived with before it does.
 */
object SenderCheck {
    const val PROTON_HEADER = "X-Tuna-Proton-Sender-Check"
    const val TUTA_HEADER = "X-Tuna-Tuta-Sender-Check"

    private const val ENVELOPE_PREFIX = "envelope="

    /** The headers backends write; a backend that stores a sender's own MIME removes these from it first. */
    val HEADERS = listOf(PROTON_HEADER, TUTA_HEADER)

    enum class Finding(val token: String) {
        /** The service flagged the mail as phishing. */
        PHISHING("phishing"),

        /** The sender could not be confirmed. */
        SENDER_UNCONFIRMED("sender-unconfirmed"),

        /** The sender check was inconclusive (a soft fail). */
        SENDER_DOUBTFUL("sender-doubtful"),

        /** The encryption does not confirm the sender. */
        ENCRYPTION_UNCONFIRMED("encryption-unconfirmed"),
    }

    data class Result(val findings: Set<Finding>, val envelopeSender: String?) {
        val isEmpty: Boolean get() = findings.isEmpty() && envelopeSender == null
    }

    /** The header value for [findings] and [envelopeSender], or null when there is nothing to say. */
    fun encode(findings: Collection<Finding>, envelopeSender: String? = null): String? {
        val entries = Finding.entries.filter { it in findings }.map { it.token }.toMutableList()
        envelopeSender?.let { address ->
            val oneLine = address.replace(Regex("\\p{Cntrl}+"), " ").replace(";", "").trim()
            if (oneLine.isNotEmpty()) entries += ENVELOPE_PREFIX + oneLine
        }
        return entries.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    /** The result [message] carries in its backend's header, empty when it carries none. */
    fun of(message: Message): Result {
        val values = HEADERS.flatMap { message.getHeader(it).toList() }
        val findings = mutableSetOf<Finding>()
        var envelope: String? = null
        for (value in values) {
            for (entry in value.split(';').map { it.trim() }) {
                if (entry.startsWith(ENVELOPE_PREFIX)) {
                    envelope = entry.removePrefix(ENVELOPE_PREFIX).trim().ifEmpty { null } ?: envelope
                } else {
                    Finding.entries.firstOrNull { it.token == entry }?.let { findings += it }
                }
            }
        }
        return Result(findings, envelope)
    }
}
