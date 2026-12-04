package net.thunderbird.backend.api.folder

import net.thunderbird.components.core.outcome.Outcome

/**
 * A backend that can rename a folder on its server. Backends opt in by implementing it, like [RemoteFolderCreator].
 */
interface RemoteFolderRenamer {
    /**
     * Renames the folder with the server id [folderServerId] to [newName], keeping it under its parent.
     * [newName] is a single name, not a path: it must not contain the path delimiter. The folders below it keep their
     * server ids and follow it.
     */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>
}

/**
 * A backend that can delete a folder on its server. Backends opt in by implementing it, like [RemoteFolderCreator].
 */
interface RemoteFolderDeleter {
    /**
     * Deletes the folder with the server id [folderServerId], as the provider's own apps do (a provider may keep
     * the folder's mail, or move it to Trash). System folders cannot be deleted.
     */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>
}

sealed interface RemoteFolderChangeOutcome {
    sealed interface Success : RemoteFolderChangeOutcome {
        /** The folder was renamed or deleted. */
        data object Done : Success
    }

    sealed interface Error : RemoteFolderChangeOutcome {
        /** The server has no folder with that id. */
        data object NotFound : Error

        /** The folder is a system folder, or the name is not a valid single folder name. */
        data class Rejected(val reason: String) : Error

        /** The server refused or the call failed. */
        data class Failed(val reason: String) : Error
    }
}
