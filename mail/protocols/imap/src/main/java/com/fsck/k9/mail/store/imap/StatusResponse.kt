package com.fsck.k9.mail.store.imap

import java.nio.charset.CharacterCodingException

private const val STATUS = "STATUS"
private const val MESSAGES = "MESSAGES"
private const val STATUS_RESPONSE_SIZE = 3

/**
 * An untagged STATUS response. See RFC 3501, section 7.2.4.
 *
 * @property messageCount `null` if the response doesn't contain a valid number of messages.
 */
internal data class StatusResponse(val name: String, val messageCount: Int?) {
    companion object {
        /** Skips responses that aren't STATUS responses or whose folder name can't be read. */
        fun parse(responses: List<ImapResponse>, folderNameCodec: FolderNameCodec): List<StatusResponse> =
            responses.mapNotNull { parseSingleLine(it, folderNameCodec) }

        private fun parseSingleLine(response: ImapResponse, folderNameCodec: FolderNameCodec): StatusResponse? {
            val isStatusResponse = !response.isTagged &&
                response.size == STATUS_RESPONSE_SIZE &&
                ImapResponseParser.equalsIgnoreCase(response[0], STATUS) &&
                response.isString(1) &&
                response.isList(2)
            if (!isStatusResponse) return null

            val messageCount = response.getList(2).getKeyedValue(MESSAGES) as? String
            return try {
                StatusResponse(
                    name = folderNameCodec.decode(response.getString(1)),
                    messageCount = messageCount?.toIntOrNull()?.takeIf { it >= 0 },
                )
            } catch (_: CharacterCodingException) {
                null
            }
        }
    }
}
