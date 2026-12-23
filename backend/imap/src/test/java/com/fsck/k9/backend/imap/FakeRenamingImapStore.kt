package com.fsck.k9.backend.imap

import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import com.fsck.k9.mail.store.imap.ImapFolder
import com.fsck.k9.mail.store.imap.ImapStore

/** A server whose folders can be listed and renamed. Always has an inbox, like the real store's folder list. */
internal class FakeRenamingImapStore : ImapStore {
    override var combinedPrefix: String? = null
    var delimiter: String? = "."
    var isOffline = false
    var onRename: () -> Boolean = { true }

    /** Called after the folder list was read, before it is returned. */
    var afterReadingFolders: () -> Unit = {}
    val serverFolders = mutableListOf(FolderListItem("INBOX", "INBOX", FolderType.INBOX))
    val renames = mutableListOf<Pair<String, String>>()

    fun addFolders(vararg serverIds: String) {
        serverFolders += serverIds.map { serverId ->
            FolderListItem(serverId, serverId.removePrefix(combinedPrefix.orEmpty()), FolderType.REGULAR)
        }
    }

    override fun getFolders(): List<FolderListItem> {
        check(!isOffline) { "The network must not be used" }
        return serverFolders.map { it.copy(folderPathDelimiter = delimiter) }.also { afterReadingFolders() }
    }

    override fun getFolder(name: String): ImapFolder = object : TestImapFolder(name) {
        override fun rename(newFolder: ImapFolder): Boolean {
            val isRenamed = onRename()
            if (isRenamed) {
                renames += serverId to newFolder.serverId
                serverFolders.replaceAll { folder ->
                    if (folder.serverId == withPrefix(serverId)) {
                        folder.copy(serverId = withPrefix(newFolder.serverId), name = newFolder.serverId)
                    } else {
                        folder
                    }
                }
            }
            return isRenamed
        }
    }

    private fun withPrefix(serverId: String) = combinedPrefix.orEmpty() + serverId

    override fun checkSettings() = throw UnsupportedOperationException("not implemented")

    override fun closeAllConnections() = throw UnsupportedOperationException("not implemented")

    override fun fetchImapPrefix() = throw UnsupportedOperationException("not implemented")
}
