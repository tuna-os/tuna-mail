package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.store.imap.ImapFolder
import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.exception.MessagingException

private const val TAG = "UnsettledRenames"

private const val EXTRA_STARTED_RENAME = "imapStartedFolderRename"
private const val EXTRA_UNSUBSCRIBED_RENAMES = "imapUnsubscribedFolderRenames"

// Folders with control characters in their server id are never renamed, so these can't be part of an id.
private const val RENAME_SEPARATOR = "\n"
private const val ID_SEPARATOR = "\t"

internal data class FolderRename(val oldServerId: String, val newServerId: String)

/**
 * Renames the server may not have finished: those whose outcome is unknown because the answer got lost, and those
 * whose new name isn't subscribed yet. A folder list refresh must not take such a folder for a removed one, as that
 * would discard the local folder. Kept in the store, so this also holds after a restart.
 */
internal class UnsettledRenames(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger,
) {
    /** The rename that was sent to the server, or is about to be, and whose outcome isn't known. */
    var startedRename: FolderRename?
        get() = readRenames(EXTRA_STARTED_RENAME).firstOrNull()
        set(value) = writeRenames(EXTRA_STARTED_RENAME, listOfNotNull(value))

    private var unsubscribedRenames: List<FolderRename>
        get() = readRenames(EXTRA_UNSUBSCRIBED_RENAMES)
        set(value) = writeRenames(EXTRA_UNSUBSCRIBED_RENAMES, value)

    /**
     * Brings the store in line with what [folderList], just read from the server, tells about earlier renames.
     *
     * @return [folderList], where the folders to show include renamed ones that aren't subscribed.
     */
    fun settle(folderList: NormalizedFolderList): NormalizedFolderList {
        startedRename?.let { rename ->
            if (folderList.isRenamed(rename)) completeInStore(rename) else startedRename = null
        }

        val renamedServerIds = unsubscribedRenames.map { it.newServerId }
        val hiddenFolders = folderList.allFolders.filter { it.serverId in renamedServerIds } - folderList.folders
        moveSubscriptions(folderList)
        return folderList.copy(folders = folderList.folders + hiddenFolders)
    }

    /** Call [moveSubscriptions] afterwards. Every step can be repeated, in case the app is stopped in between. */
    fun completeInStore(rename: FolderRename) {
        val storedServerIds = backendStorage.getFolderServerIds()
        if (rename.oldServerId in storedServerIds) {
            backendStorage.updateFolders {
                // The server had no such folder before the rename, so what is stored is a leftover of a removed one.
                if (rename.newServerId in storedServerIds) deleteFolders(listOf(rename.newServerId))
                changeFolderServerId(rename.oldServerId, rename.newServerId, name = rename.newServerId)
            }
        }

        // If the old name wasn't subscribed yet either, the subscription is still with the name before that.
        val (previousRenames, otherRenames) = unsubscribedRenames
            .filter { it.newServerId != rename.newServerId }
            .partition { it.newServerId == rename.oldServerId }
        val subscribedServerId = previousRenames.firstOrNull()?.oldServerId ?: rename.oldServerId
        unsubscribedRenames = otherRenames + FolderRename(subscribedServerId, rename.newServerId)
        startedRename = null
    }

    /**
     * Subscribes to the new names and then unsubscribes from the old ones. The server doesn't do so by itself, and
     * without it the folder would disappear for accounts that show only subscribed folders. What fails is tried again
     * with the next folder list.
     */
    fun moveSubscriptions(folderList: NormalizedFolderList) {
        val renames = unsubscribedRenames
        if (renames.isEmpty()) return

        unsubscribedRenames = renames.filter { rename ->
            val isFolderPresent = folderList.findFolder(rename.newServerId) != null
            val isSubscribed = isFolderPresent && isAccepted(rename.newServerId) { subscribe() }
            if (isSubscribed && !folderList.contains(rename.oldServerId)) {
                isAccepted(rename.oldServerId) { unsubscribe() }
            }
            isFolderPresent && !isSubscribed
        }
    }

    private fun isAccepted(serverId: String, command: ImapFolder.() -> Boolean): Boolean = try {
        imapStore.getFolder(serverId).command()
    } catch (e: MessagingException) {
        logger.warn(TAG, e) { "Could not change a folder subscription" }
        false
    }

    private fun readRenames(name: String): List<FolderRename> =
        backendStorage.getExtraString(name).orEmpty()
            .split(RENAME_SEPARATOR)
            .filter { ID_SEPARATOR in it }
            .map { FolderRename(it.substringBefore(ID_SEPARATOR), it.substringAfter(ID_SEPARATOR)) }

    private fun writeRenames(name: String, renames: List<FolderRename>) {
        val value = renames.joinToString(RENAME_SEPARATOR) { it.oldServerId + ID_SEPARATOR + it.newServerId }
        backendStorage.setExtraString(name, value)
    }
}
