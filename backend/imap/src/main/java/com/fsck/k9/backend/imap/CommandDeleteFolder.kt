package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException

private const val TAG = "CommandDeleteFolder"

/**
 * Deletes an empty folder without subfolders. The IMAP command DELETE permanently erases the messages in a folder, so a
 * folder is only deleted right after the server said that it has none.
 */
internal class CommandDeleteFolder(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger,
) {
    private val renameableFolders = RenameableFolders(backendStorage)
    private val unsettledRenames = UnsettledRenames(backendStorage, imapStore, logger)

    /**
     * Whether the folder could be deleted, if it is empty, when the folder list was last read. Doesn't use the network.
     */
    fun canDelete(folderServerId: String): Boolean = folderServerId in renameableFolders

    /** Must not run at the same time as [CommandRefreshFolderList] or [CommandRenameFolder]. */
    fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> = try {
        deleteOnServer(folderServerId)
    } catch (e: MessagingException) {
        logger.error(TAG, e) { "Could not delete a folder" }
        failed(e.message ?: "The folder could not be deleted")
    }

    private fun deleteOnServer(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        val folderList = unsettledRenames.settle(imapStore.getNormalizedFolderList())
        renameableFolders.update(folderList)

        val folder = folderList.findFolder(folderServerId)

        return when {
            folder == null -> Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound)

            !folderList.isRenameable(folder) -> rejected("This folder can't be deleted")

            // Has to stay directly before sending DELETE, as messages that arrive in between are lost.
            imapStore.getFolder(folderServerId).fetchMessageCount() != 0 ->
                rejected("The folder still contains messages. Move or delete them first")

            !sendDelete(folderServerId) -> failed("The server refused to delete the folder")

            else -> {
                removeDeletedFolder(folderServerId, folderList)
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
            }
        }
    }

    /** Returns `false` if the server refused. */
    private fun sendDelete(folderServerId: String): Boolean = try {
        imapStore.getFolder(folderServerId).delete()
    } catch (e: MessagingException) {
        val folderList = readFolderList()
        if (folderList == null || folderList.findFolder(folderServerId) != null) throw e
        true
    }

    private fun removeDeletedFolder(folderServerId: String, previousFolderList: NormalizedFolderList) {
        unsettledRenames.unsubscribeDeletedFolder(folderServerId)

        // A folder that is hidden, because only subscribed folders are shown, isn't in the store.
        if (folderServerId in backendStorage.getFolderServerIds()) {
            backendStorage.updateFolders { deleteFolders(listOf(folderServerId)) }
        }

        // Only the server knows whether the parent has other subfolders. The folder is deleted even if it doesn't tell.
        val folderList = readFolderList() ?: previousFolderList.withoutFolder(folderServerId)
        renameableFolders.update(unsettledRenames.settle(folderList))
    }

    private fun readFolderList(): NormalizedFolderList? = try {
        imapStore.getNormalizedFolderList()
    } catch (e: MessagingException) {
        logger.warn(TAG, e) { "Could not read the folder list after deleting a folder" }
        null
    }

    private fun rejected(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected(reason))

    private fun failed(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Failed(reason))
}
