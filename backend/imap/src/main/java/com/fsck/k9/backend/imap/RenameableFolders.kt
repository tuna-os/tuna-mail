package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import com.fsck.k9.mail.store.imap.ImapFolderList
import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

private const val EXTRA_RENAMEABLE_FOLDER_IDS = "imapRenameableFolderIds"
private const val EXTRA_FOLDER_PATH_DELIMITER = "imapFolderPathDelimiter"

// Folders with control characters in their server id are never renameable, so this can't be part of an id.
private const val LIST_SEPARATOR = "\n"

private val GMAIL_PREFIXES = listOf("[Gmail]/", "[Google Mail]/")

/**
 * The server ids of the folders that can be renamed, or deleted if they are empty, and the server's hierarchy
 * delimiter, as of the last folder list read from the server. Kept in the store, so they are known without asking the
 * server, also after a restart.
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

/** An [ImapFolderList] with the server ids the store uses, i.e. without [prefix]. */
internal data class NormalizedFolderList(
    val folders: List<FolderListItem>,
    val allFolders: List<FolderListItem>,
    private val serverIds: Set<String>,
    private val parentServerIds: Set<String>,
    val delimiter: FolderPathDelimiter?,
    private val prefix: String?,
) {
    /** Whether the folder can be renamed. Only such folders can be deleted, too, provided they are empty. */
    fun isRenameable(folder: FolderListItem): Boolean {
        val serverId = folder.serverId
        return folder.type == FolderType.REGULAR &&
            !isInbox(serverId) &&
            serverId.none { it.isISOControl() } &&
            GMAIL_PREFIXES.none { serverId.startsWith(it) } &&
            !isAmbiguous(serverId) &&
            serverId !in parentServerIds
    }

    /** Whether this server id is in use, if only by a name that can't be selected. INBOX is not case-sensitive. */
    fun contains(serverId: String): Boolean = isInbox(serverId) || serverId in serverIds

    fun findFolder(serverId: String): FolderListItem? = allFolders.firstOrNull { it.serverId == serverId }

    /** Whether this list, read after [rename] was sent to the server, shows that the server carried it out. */
    fun isRenamed(rename: FolderRename): Boolean =
        findFolder(rename.oldServerId) == null && findFolder(rename.newServerId) != null

    /** The list after [rename] on the server. */
    fun withRenamed(rename: FolderRename): NormalizedFolderList {
        fun List<FolderListItem>.withRenamed() = map {
            if (it.serverId == rename.oldServerId) it.copy(serverId = rename.newServerId) else it
        }
        return copy(
            folders = folders.withRenamed(),
            allFolders = allFolders.withRenamed(),
            serverIds = serverIds - rename.oldServerId + rename.newServerId,
        )
    }

    /** The list after the folder was deleted on the server. Its parent still counts as a folder with subfolders. */
    fun withoutFolder(serverId: String): NormalizedFolderList = copy(
        folders = folders.filterNot { it.serverId == serverId },
        allFolders = allFolders.filterNot { it.serverId == serverId },
        serverIds = serverIds - serverId,
    )

    private fun isInbox(serverId: String) = serverId.equals("INBOX", ignoreCase = true)

    /** Commands don't add the prefix to an id that starts with it, so they would use another folder. */
    private fun isAmbiguous(serverId: String) = !prefix.isNullOrEmpty() && serverId.startsWith(prefix)
}

internal fun ImapStore.getNormalizedFolderList(): NormalizedFolderList {
    val folderList = getFolderList()

    // Reading the list may be what finds out the prefix, so don't use it before.
    fun List<FolderListItem>.normalize() = map { it.copy(serverId = normalizeServerId(it.serverId)) }
    return NormalizedFolderList(
        folders = folderList.folders.normalize(),
        allFolders = folderList.allFolders.normalize(),
        serverIds = folderList.serverIds.mapTo(mutableSetOf()) { normalizeServerId(it) },
        parentServerIds = folderList.parentServerIds.mapTo(mutableSetOf()) { normalizeServerId(it) },
        delimiter = folderList.allFolders.firstNotNullOfOrNull { it.folderPathDelimiter },
        prefix = combinedPrefix,
    )
}

private fun ImapStore.normalizeServerId(serverId: String): String =
    combinedPrefix?.let { serverId.removePrefix(prefix = it) } ?: serverId
