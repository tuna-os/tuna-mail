package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

private const val TAG = "CommandRenameFolder"

/**
 * Renames a folder without subfolders. An IMAP folder's server id is its path, so the rename changes it. The local
 * folder is changed in place; a folder list refresh would replace it with a new, empty one.
 */
internal class CommandRenameFolder(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger,
) {
    private val renameableFolders = RenameableFolders(backendStorage)

    /** See [RenameableFolders.folderPathDelimiter]. */
    val folderPathDelimiter: FolderPathDelimiter get() = renameableFolders.folderPathDelimiter

    /** Whether the folder was renameable when the folder list was last read. Doesn't use the network. */
    fun canRename(folderServerId: String): Boolean = folderServerId in renameableFolders

    /** Must not run at the same time as [CommandRefreshFolderList]. */
    fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> = try {
        if (newName.isBlank() || newName.any { it.isISOControl() }) {
            rejected("Not a valid folder name")
        } else {
            renameOnServer(folderServerId, newName)
        }
    } catch (e: MessagingException) {
        logger.error(TAG, e) { "Could not rename a folder" }
        failed(e.message ?: "The folder could not be renamed")
    }

    private fun renameOnServer(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        val folderList = imapStore.normalizeFolders(imapStore.getFolders())
        val folder = folderList.folders.firstOrNull { it.serverId == folderServerId }
        val newServerId = folderList.parentPathOf(folderServerId) + newName

        return when {
            folder == null -> Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound)

            folderList.delimiter != null && folderList.delimiter in newName ->
                rejected("A folder name can't contain ${folderList.delimiter}")

            !folderList.isRenameable(folder) -> rejected("This folder can't be renamed")

            folderList.contains(newServerId) -> rejected("A folder with this name already exists")

            !imapStore.getFolder(folderServerId).rename(imapStore.getFolder(newServerId)) ->
                failed("The server refused to rename the folder")

            else -> {
                renameInStore(folderServerId, newServerId)
                val renamedFolders = folderList.folders.map {
                    if (it == folder) it.copy(serverId = newServerId) else it
                }
                renameableFolders.update(folderList.copy(folders = renamedFolders))
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
            }
        }
    }

    private fun renameInStore(folderServerId: String, newServerId: String) {
        val isNewServerIdStored = newServerId in backendStorage.getFolderServerIds()
        backendStorage.updateFolders {
            // The server had no such folder before the rename, so what is stored is a leftover of a removed one.
            if (isNewServerIdStored) deleteFolders(listOf(newServerId))
            changeFolderServerId(folderServerId, newServerId, name = newServerId)
        }
    }

    /** The path up to and including the last delimiter; empty for a top-level folder. */
    private fun NormalizedFolderList.parentPathOf(serverId: String): String =
        if (delimiter == null || delimiter !in serverId) {
            ""
        } else {
            serverId.substringBeforeLast(delimiter) + delimiter
        }

    private fun rejected(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected(reason))

    private fun failed(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Failed(reason))
}
