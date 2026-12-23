package com.fsck.k9.mail.store.imap

import net.thunderbird.core.common.exception.MessagingException

interface ImapStore {
    /**
     * The IMAP prefix combined with the Path delimiter given by the server.
     */
    val combinedPrefix: String?

    @Throws(MessagingException::class)
    fun checkSettings()

    fun getFolder(name: String): ImapFolder

    @Throws(MessagingException::class)
    fun getFolders(): List<FolderListItem>

    /** Like [getFolders], but also tells what the server has beyond the folders to show. */
    @Throws(MessagingException::class)
    fun getFolderList(): ImapFolderList

    fun closeAllConnections()

    fun fetchImapPrefix()
}
