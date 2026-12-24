package com.fsck.k9.mail.store.imap

/**
 * The server's folder list.
 *
 * @property folders The folders to show: only the subscribed ones if the account is configured that way.
 * @property allFolders All selectable folders, whether or not they are subscribed.
 * @property serverIds All names in use, including those that can't be selected.
 * @property parentServerIds The names that have others below them in the hierarchy.
 */
data class ImapFolderList(
    val folders: List<FolderListItem>,
    val allFolders: List<FolderListItem>,
    val serverIds: Set<String>,
    val parentServerIds: Set<String>,
)
