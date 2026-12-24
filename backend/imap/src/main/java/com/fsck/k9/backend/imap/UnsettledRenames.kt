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
private const val EXTRA_OLD_NAMES_TO_UNSUBSCRIBE = "imapOldFolderNamesToUnsubscribe"

// Folders with control characters in their server id are never renamed, so these can't be part of an id.
private const val RENAME_SEPARATOR = "\n"
private const val ID_SEPARATOR = "\t"

private const val STARTED_RENAME_FIELD_COUNT = 3

internal data class FolderRename(val oldServerId: String, val newServerId: String)

/** @property wasSubscribed Whether the folder was subscribed before the rename, so its new name has to be, too. */
internal data class StartedRename(val rename: FolderRename, val wasSubscribed: Boolean)

/**
 * Renames the server may not have finished: those whose outcome is unknown because the answer got lost, and those
 * whose new name isn't subscribed yet although the old one was. A folder list refresh must not take such a folder for
 * a removed one, as that would discard the local folder. Old names that still have to be unsubscribed, including those
 * of deleted folders, are kept separately, as they don't affect which folders are shown. All of this is in the store,
 * so it survives a restart.
 */
internal class UnsettledRenames(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger,
) {
    /** The rename that was sent to the server, or is about to be, and whose outcome isn't known. */
    var startedRename: StartedRename?
        get() {
            val fields = backendStorage.getExtraString(EXTRA_STARTED_RENAME).orEmpty().split(ID_SEPARATOR)
            if (fields.size != STARTED_RENAME_FIELD_COUNT) return null
            val (oldServerId, newServerId, wasSubscribed) = fields
            return StartedRename(FolderRename(oldServerId, newServerId), wasSubscribed.toBoolean())
        }
        set(value) {
            val fields = value?.run { listOf(rename.oldServerId, rename.newServerId, wasSubscribed.toString()) }
            backendStorage.setExtraString(EXTRA_STARTED_RENAME, fields.orEmpty().joinToString(ID_SEPARATOR))
        }

    private var unsubscribedRenames: List<FolderRename>
        get() = readRenames(EXTRA_UNSUBSCRIBED_RENAMES)
        set(value) = writeRenames(EXTRA_UNSUBSCRIBED_RENAMES, value)

    /** Server ids from before a rename, or of deleted folders, whose subscription may still exist. */
    private var oldNamesToUnsubscribe: List<String>
        get() = backendStorage.getExtraString(EXTRA_OLD_NAMES_TO_UNSUBSCRIBE).orEmpty()
            .split(RENAME_SEPARATOR)
            .filter { it.isNotEmpty() }
        set(value) = backendStorage.setExtraString(EXTRA_OLD_NAMES_TO_UNSUBSCRIBE, value.joinToString(RENAME_SEPARATOR))

    /**
     * Brings the store in line with what [folderList], just read from the server, tells about earlier renames.
     *
     * @return [folderList], where the folders to show include renamed ones that aren't subscribed.
     */
    fun settle(folderList: NormalizedFolderList): NormalizedFolderList {
        startedRename?.let { (rename, _) ->
            if (folderList.isRenamed(rename)) completeStartedRename() else startedRename = null
        }

        val renamedServerIds = unsubscribedRenames.map { it.newServerId }
        val hiddenFolders = folderList.allFolders.filter { it.serverId in renamedServerIds } - folderList.folders
        moveSubscriptions(folderList)
        return folderList.copy(folders = folderList.folders + hiddenFolders)
    }

    /**
     * Call this when the server has carried out [startedRename], and [moveSubscriptions] afterwards. Every step can be
     * repeated, in case the app is stopped in between.
     */
    fun completeStartedRename() {
        val (rename, wasSubscribed) = startedRename ?: return
        val storedServerIds = backendStorage.getFolderServerIds()
        if (rename.oldServerId in storedServerIds) {
            backendStorage.updateFolders {
                // The server had no such folder before the rename, so what is stored is a leftover of a removed one.
                if (rename.newServerId in storedServerIds) deleteFolders(listOf(rename.newServerId))
                changeFolderServerId(rename.oldServerId, rename.newServerId, name = rename.newServerId)
            }
        }

        // An entry for the new name can only come from an earlier run that was interrupted, so it is complete: settle()
        // runs before every new rename and drops entries whose new folder isn't on the server, and a rename to a name
        // that is on the server is rejected.
        if (unsubscribedRenames.none { it.newServerId == rename.newServerId }) {
            replacePreviousRenames(rename, wasSubscribed)
        }
        startedRename = null
    }

    /** Remembers which names to subscribe to and to unsubscribe from if the folder was renamed before, too. */
    private fun replacePreviousRenames(rename: FolderRename, wasSubscribed: Boolean) {
        val (previousRenames, otherRenames) = unsubscribedRenames.partition { it.newServerId == rename.oldServerId }
        val previousServerIds = previousRenames.map { it.oldServerId }
        val subscribedServerId = if (wasSubscribed) {
            // Written first, so that no old name is forgotten if the app is stopped in between.
            oldNamesToUnsubscribe = (oldNamesToUnsubscribe + previousServerIds).distinct()
            rename.oldServerId
        } else {
            // If the old name wasn't subscribed yet either, the subscription is still with the name before that.
            previousServerIds.firstOrNull()
        }
        unsubscribedRenames = otherRenames +
            listOfNotNull(subscribedServerId?.let { FolderRename(it, rename.newServerId) })
    }

    /**
     * Subscribes to the new names and then unsubscribes from the old ones. The server doesn't do so by itself, and
     * without it the folder would disappear for accounts that show only subscribed folders. What fails is tried again
     * with the next folder list. The two are tried again independently, so that a new name which was subscribed once is
     * never subscribed again only because the old one can't be unsubscribed. A command the server refuses counts as
     * done if the server already has the wanted state.
     */
    fun moveSubscriptions(folderList: NormalizedFolderList) {
        subscribeNewNames(folderList)
        unsubscribeOldNames(folderList)
    }

    /**
     * Call this when the server has deleted the folder, and [settle] with a later folder list afterwards. Deleting a
     * folder doesn't remove its subscription.
     */
    fun unsubscribeDeletedFolder(serverId: String) {
        oldNamesToUnsubscribe = (oldNamesToUnsubscribe + serverId).distinct()
    }

    private fun subscribeNewNames(folderList: NormalizedFolderList) {
        val renames = unsubscribedRenames
        if (renames.isEmpty()) return

        val (remainingRenames, finishedRenames) = renames.partition { rename ->
            val isFolderPresent = folderList.findFolder(rename.newServerId) != null
            isFolderPresent && !isAccepted(rename.newServerId) { subscribe() || isSubscribed() }
        }
        // In this order, so that no old name is forgotten if the app is stopped in between.
        oldNamesToUnsubscribe = (oldNamesToUnsubscribe + finishedRenames.map { it.oldServerId }).distinct()
        unsubscribedRenames = remainingRenames
    }

    /**
     * Drops an old name without unsubscribing if it is in use again, as its subscription is then not ours to remove. A
     * server may refuse to unsubscribe a name that isn't subscribed any more, so that counts as done, too.
     */
    private fun unsubscribeOldNames(folderList: NormalizedFolderList) {
        val oldNames = oldNamesToUnsubscribe
        if (oldNames.isEmpty()) return

        oldNamesToUnsubscribe = oldNames.filterNot { oldServerId ->
            folderList.contains(oldServerId) || isAccepted(oldServerId) { unsubscribe() || !isSubscribed() }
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
