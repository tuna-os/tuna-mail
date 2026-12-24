package com.fsck.k9.backend.imap

import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import com.fsck.k9.mail.store.imap.ImapFolder
import com.fsck.k9.mail.store.imap.ImapFolderList
import com.fsck.k9.mail.store.imap.ImapStore

/** A server whose folders can be listed, renamed and deleted. Always has an inbox, like the real store's list. */
internal class FakeRenamingImapStore : ImapStore {
    override var combinedPrefix: String? = null
    var delimiter: String? = "."
    var isOffline = false
    var isSubscribedFoldersOnly = false

    /** Called before the server renames a folder. Return `false` to refuse. */
    var onRename: () -> Boolean = { true }

    /** Called after the server renamed a folder, before the answer arrives. */
    var afterRename: () -> Unit = {}

    /** Called before the server deletes a folder. Return `false` to refuse. */
    var onDelete: () -> Boolean = { true }

    /** Called after the server deleted a folder, before the answer arrives. */
    var afterDelete: () -> Unit = {}

    /** Called before the server tells how many messages a folder contains. */
    var beforeReadingMessageCount: () -> Unit = {}

    /** Called before the server tells whether a folder is subscribed. */
    var beforeReadingSubscription: () -> Unit = {}

    /** Return `false` to refuse. */
    var onSubscribe: () -> Boolean = { true }

    /** Return `false` to refuse. */
    var onUnsubscribe: () -> Boolean = { true }

    /** Called before the folder list is read. */
    var beforeReadingFolders: () -> Unit = {}

    /** Called after the folder list was read, before it is returned. */
    var afterReadingFolders: () -> Unit = {}
    val serverFolders = mutableListOf(FolderListItem("INBOX", "INBOX", FolderType.INBOX))

    /** Names in the hierarchy that can't be selected. */
    val nonSelectableNames = mutableListOf<String>()
    val subscriptions = mutableSetOf("INBOX")
    val renames = mutableListOf<Pair<String, String>>()

    /** The server ids of all DELETE commands, including refused ones. */
    val deleteCommands = mutableListOf<String>()

    /** The number of messages by server id, for folders that aren't empty. */
    val messageCounts = mutableMapOf<String, Int>()

    fun addFolders(vararg serverIds: String) {
        serverFolders += serverIds.map { serverId ->
            FolderListItem(serverId, serverId.removePrefix(combinedPrefix.orEmpty()), FolderType.REGULAR)
        }
        subscriptions += serverIds
    }

    override fun getFolders(): List<FolderListItem> = getFolderList().folders

    override fun getFolderList(): ImapFolderList {
        check(!isOffline) { "The network must not be used" }
        beforeReadingFolders()
        val allFolders = serverFolders.map { it.copy(folderPathDelimiter = delimiter) }
        val serverIds = allFolders.map { it.serverId } + nonSelectableNames
        return ImapFolderList(
            folders = allFolders.filter { !isSubscribedFoldersOnly || it.serverId in subscriptions },
            allFolders = allFolders,
            serverIds = serverIds.toSet(),
            parentServerIds = serverIds.filterTo(mutableSetOf()) { parent ->
                delimiter != null && serverIds.any { it.startsWith(parent + delimiter) }
            },
        ).also { afterReadingFolders() }
    }

    override fun getFolder(name: String): ImapFolder = object : TestImapFolder(name) {
        override fun rename(newFolder: ImapFolder): Boolean {
            val isRenamed = onRename()
            if (isRenamed) {
                renames += serverId to newFolder.serverId
                renameOnServer(serverId, newFolder.serverId)
                afterRename()
            }
            return isRenamed
        }

        override fun fetchMessageCount(): Int {
            beforeReadingMessageCount()
            return messageCounts[withPrefix(serverId)] ?: 0
        }

        override fun delete(): Boolean {
            deleteCommands += serverId
            val isDeleted = onDelete()
            if (isDeleted) {
                serverFolders.removeAll { it.serverId == withPrefix(serverId) }
                afterDelete()
            }
            return isDeleted
        }

        override fun isSubscribed(): Boolean {
            beforeReadingSubscription()
            return withPrefix(serverId) in subscriptions
        }

        override fun subscribe(): Boolean = onSubscribe().also { isAccepted ->
            if (isAccepted) subscriptions += withPrefix(serverId)
        }

        override fun unsubscribe(): Boolean = onUnsubscribe() && subscriptions.remove(withPrefix(serverId))
    }

    fun renameOnServer(serverId: String, newServerId: String) {
        serverFolders.replaceAll { folder ->
            if (folder.serverId == withPrefix(serverId)) {
                folder.copy(serverId = withPrefix(newServerId), name = newServerId)
            } else {
                folder
            }
        }
    }

    private fun withPrefix(serverId: String) = combinedPrefix.orEmpty() + serverId

    override fun checkSettings() = throw UnsupportedOperationException("not implemented")

    override fun closeAllConnections() = throw UnsupportedOperationException("not implemented")

    override fun fetchImapPrefix() = throw UnsupportedOperationException("not implemented")
}
