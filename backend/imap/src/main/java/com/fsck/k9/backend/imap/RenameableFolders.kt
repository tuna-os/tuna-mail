package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

private const val EXTRA_RENAMEABLE_FOLDER_IDS = "imapRenameableFolderIds"
private const val EXTRA_FOLDER_PATH_DELIMITER = "imapFolderPathDelimiter"

// Folders with control characters in their server id are never renameable, so this can't be part of an id.
private const val LIST_SEPARATOR = "\n"

private val GMAIL_PREFIXES = listOf("[Gmail]/", "[Google Mail]/")

/**
 * The server ids of the folders that can be renamed and the server's hierarchy delimiter, as of the last folder list
 * read from the server. Kept in the store, so they are known without asking the server, also after a restart.
 */
internal class RenameableFolders(private val backendStorage: BackendStorage) {
    /** Empty if the server's folders have no hierarchy. */
    val folderPathDelimiter: FolderPathDelimiter
        get() = backendStorage.getExtraString(EXTRA_FOLDER_PATH_DELIMITER) ?: FOLDER_DEFAULT_PATH_DELIMITER

    operator fun contains(folderServerId: String): Boolean {
        val serverIds = backendStorage.getExtraString(EXTRA_RENAMEABLE_FOLDER_IDS).orEmpty().split(LIST_SEPARATOR)
        return folderServerId.isNotEmpty() && folderServerId in serverIds
    }

    fun update(folderList: NormalizedFolderList) {
        val serverIds = folderList.folders.filter { folderList.isRenameable(it) }.map { it.serverId }
        backendStorage.setExtraString(EXTRA_RENAMEABLE_FOLDER_IDS, serverIds.joinToString(LIST_SEPARATOR))
        backendStorage.setExtraString(EXTRA_FOLDER_PATH_DELIMITER, folderList.delimiter.orEmpty())
    }
}

/** The server's folders with the server ids the store uses for them, i.e. without [prefix]. */
internal data class NormalizedFolderList(
    val folders: List<FolderListItem>,
    val delimiter: FolderPathDelimiter?,
    private val prefix: String?,
) {
    fun isRenameable(folder: FolderListItem): Boolean {
        val serverId = folder.serverId
        return folder.type == FolderType.REGULAR &&
            !isInbox(serverId) &&
            serverId.none { it.isISOControl() } &&
            GMAIL_PREFIXES.none { serverId.startsWith(it) } &&
            !isAmbiguous(serverId) &&
            !hasSubfolders(serverId)
    }

    /** Whether a folder with this server id exists. The name of the inbox is not case-sensitive. */
    fun contains(serverId: String): Boolean = isInbox(serverId) || folders.any { it.serverId == serverId }

    private fun isInbox(serverId: String) = serverId.equals("INBOX", ignoreCase = true)

    /** Commands don't add the prefix to an id that starts with it, so they would use another folder. */
    private fun isAmbiguous(serverId: String) = !prefix.isNullOrEmpty() && serverId.startsWith(prefix)

    private fun hasSubfolders(serverId: String) =
        delimiter != null && folders.any { it.serverId.startsWith(serverId + delimiter) }
}

/** Call this after [ImapStore.getFolders], which may be what finds out the prefix. */
internal fun ImapStore.normalizeFolders(folders: List<FolderListItem>) = NormalizedFolderList(
    folders = folders.map { it.copy(serverId = normalizeServerId(it.serverId)) },
    delimiter = folders.firstNotNullOfOrNull { it.folderPathDelimiter },
    prefix = combinedPrefix,
)

internal fun ImapStore.normalizeServerId(serverId: String): String =
    combinedPrefix?.let { serverId.removePrefix(prefix = it) } ?: serverId
