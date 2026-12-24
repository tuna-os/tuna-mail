package net.thunderbird.backend.api.folder

import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

/**
 * A backend that can rename a folder on its server. Backends opt in by implementing it, like [RemoteFolderCreator].
 */
interface RemoteFolderRenamer {
    /** False for a no-op implementation returned when the backend doesn't support renaming. */
    val isRenameSupported: Boolean get() = true

    /**
     * What separates the names in a folder's path, or an empty string if folders can't have subfolders. May read the
     * database, so don't call it on the main thread.
     */
    val folderPathDelimiter: FolderPathDelimiter get() = FOLDER_DEFAULT_PATH_DELIMITER

    /**
     * Whether the backend considers [folderServerId] safe to rename; unknown and system folders return false. May read
     * the database, so don't call it on the main thread.
     */
    fun canRename(folderServerId: String): Boolean = false

    /**
     * Renames the folder with the server id [folderServerId] to [newName], keeping it under its parent.
     * [newName] is a single name, not a path: it must not contain [folderPathDelimiter]. The folders below it keep
     * their server ids and follow it. Where the server id is the path (IMAP), the renamed folder gets a new server id,
     * and a folder with subfolders can't be renamed.
     */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>

    fun interface Factory {
        /** May create the account's backend, which can block, so don't call it on the main thread. */
        suspend fun create(accountId: AccountId): RemoteFolderRenamer
    }
}

/**
 * A backend that can delete a folder on its server. Backends opt in by implementing it, like [RemoteFolderCreator].
 */
interface RemoteFolderDeleter {
    /** False for a no-op implementation returned when the backend doesn't support deletion. */
    val isDeleteSupported: Boolean get() = true

    /**
     * Whether the backend considers [folderServerId] safe to delete; unknown and system folders return false. May read
     * the database, so don't call it on the main thread.
     */
    fun canDelete(folderServerId: String): Boolean = false

    /**
     * Deletes the folder with the server id [folderServerId], as the provider's own apps do (a provider may keep
     * the folder's mail, or move it to Trash). System folders cannot be deleted. A provider may also refuse a folder
     * that is not empty or has subfolders.
     */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>

    fun interface Factory {
        /** May create the account's backend, which can block, so don't call it on the main thread. */
        suspend fun create(accountId: AccountId): RemoteFolderDeleter
    }
}

sealed interface RemoteFolderChangeOutcome {
    sealed interface Success : RemoteFolderChangeOutcome {
        /** The folder was renamed or deleted. */
        data object Done : Success
    }

    sealed interface Error : RemoteFolderChangeOutcome {
        /** The server has no folder with that id. */
        data object NotFound : Error

        /** The backend doesn't allow this change, e.g. for a system folder or an invalid folder name. */
        data class Rejected(val reason: String) : Error

        /** The server refused or the call failed. */
        data class Failed(val reason: String) : Error
    }
}
