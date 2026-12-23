package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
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
    backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger,
) {
    private val renameableFolders = RenameableFolders(backendStorage)
    private val unsettledRenames = UnsettledRenames(backendStorage, imapStore, logger)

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
        val interruptedRename = unsettledRenames.startedRename?.rename
        val folderList = unsettledRenames.settle(imapStore.getNormalizedFolderList())
        renameableFolders.update(folderList)

        val folder = folderList.findFolder(folderServerId)
        val rename = FolderRename(folderServerId, folderList.parentPathOf(folderServerId) + newName)

        return when {
            // The user tries again, but the server did it the first time.
            folder == null && rename == interruptedRename && folderList.isRenamed(rename) -> done()

            folder == null -> Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound)

            folderList.delimiter != null && folderList.delimiter in newName ->
                rejected("A folder name can't contain ${folderList.delimiter}")

            !folderList.isRenameable(folder) -> rejected("This folder can't be renamed")

            folderList.contains(rename.newServerId) -> rejected("A folder with this name already exists")

            !sendRename(rename) -> failed("The server refused to rename the folder")

            else -> {
                unsettledRenames.completeStartedRename()
                val newFolderList = folderList.withRenamed(rename)
                renameableFolders.update(newFolderList)
                unsettledRenames.moveSubscriptions(newFolderList)
                done()
            }
        }
    }

    /** Returns `false` if the server refused. If it is unknown what the server did, a later folder list will tell. */
    private fun sendRename(rename: FolderRename): Boolean {
        val folder = imapStore.getFolder(rename.oldServerId)
        // Afterwards it can't be told any more, as some servers move the subscription and others don't.
        unsettledRenames.startedRename = StartedRename(rename, wasSubscribed = folder.isSubscribed())
        val isRenamed = try {
            folder.rename(imapStore.getFolder(rename.newServerId))
        } catch (e: MessagingException) {
            if (!isRenamedOnServer(rename)) throw e
            true
        }
        if (!isRenamed) unsettledRenames.startedRename = null
        return isRenamed
    }

    private fun isRenamedOnServer(rename: FolderRename): Boolean = try {
        imapStore.getNormalizedFolderList().isRenamed(rename)
    } catch (e: MessagingException) {
        logger.warn(TAG, e) { "Could not check whether the server renamed a folder" }
        false
    }

    /** The path up to and including the last delimiter; empty for a top-level folder. */
    private fun NormalizedFolderList.parentPathOf(serverId: String): String =
        if (delimiter == null || delimiter !in serverId) {
            ""
        } else {
            serverId.substringBeforeLast(delimiter) + delimiter
        }

    private fun done() = Outcome.success(RemoteFolderChangeOutcome.Success.Done)

    private fun rejected(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected(reason))

    private fun failed(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Failed(reason))
}
