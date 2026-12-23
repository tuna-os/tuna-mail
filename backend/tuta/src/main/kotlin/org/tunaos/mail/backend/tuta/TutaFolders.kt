package org.tunaos.mail.backend.tuta

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.mail.FolderType
import kotlinx.coroutines.runBlocking
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter
import net.thunderbird.legacy.logging.Log
import org.tunaos.mail.backend.folders.RemoteFolderNode
import org.tunaos.mail.backend.folders.RemoteFolderProvider
import org.tunaos.mail.backend.folders.RemoteFolderTree
import org.tunaos.tuta.Folder
import org.tunaos.tuta.FolderRole

/**
 * Mirrors Tuta's folder tree into the store ([RemoteFolderTree]) and remembers each folder's role. A folder's server
 * id is Tuta's compound folder id, and its type comes from its role.
 */
internal class TutaFolders(
    backendStorage: BackendStorage,
    private val connection: TutaConnection,
) {
    private val provider = Provider()
    private val tree = RemoteFolderTree(backendStorage, provider)

    @Volatile
    private var roles: Map<String, FolderRole> = emptyMap()

    fun refreshFolderList(): FolderPathDelimiter {
        tree.mirror(runBlocking { provider.list() })
        return FOLDER_DEFAULT_PATH_DELIMITER
    }

    fun isChangeable(folderServerId: String): Boolean = tree.isChangeable(folderServerId)

    /**
     * Creates the folder at [path] (`Parent/Child`; the parent must exist). A folder already at [path] counts as
     * created unless [mustCreate].
     */
    suspend fun create(
        path: String,
        mustCreate: Boolean,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> = tree.create(path, mustCreate)

    /** Renames the custom folder [folderServerId] to the single name [newName], keeping its parent. */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        tree.rename(folderServerId, newName)

    /** Deletes the custom folder [folderServerId] as Tuta's apps do (Tuta trashes a folder that holds mail). */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> = tree.delete(folderServerId)

    /** Takes the tree a sync page carried, so later role lookups need no request. */
    fun remember(folders: List<Folder>) {
        roles = folders.associate { it.id to it.role }
    }

    fun roleOf(folderServerId: String): FolderRole? {
        if (folderServerId !in roles) refreshFolderList()
        return roles[folderServerId]
    }

    /** The id of the folder with [role] (a system folder), or null when the account has none. */
    fun folderWithRole(role: FolderRole): String? {
        if (roles.isEmpty()) refreshFolderList()
        return roles.entries.firstOrNull { it.value == role }?.key
    }

    private inner class Provider : RemoteFolderProvider<Folder> {
        override val name = "Tuta"

        override suspend fun list(): List<Folder> =
            connection.suspendCall { sync(it, folder = null, limit = 1, offset = 0) }.folders

        override suspend fun create(name: String, parentId: String?) {
            connection.suspendCall { createFolder(it, name, parentId) }
        }

        override suspend fun rename(id: String, name: String) {
            connection.suspendCall { renameFolder(it, id, name) }
        }

        override suspend fun delete(id: String) {
            connection.suspendCall { deleteFolder(it, id) }
        }

        override fun toNode(folder: Folder) = RemoteFolderNode(
            id = folder.id,
            parentId = folder.parent,
            label = folder.label,
            type = folder.role.toFolderType(),
            isChangeable = folder.role == FolderRole.OTHER,
            canHoldChildren = true,
        )

        override fun onMirrored(folders: List<Folder>) = remember(folders)

        override fun onChangeFailed(what: String, cause: MessagingException) {
            Log.w(TAG, cause, "Could not $what a Tuta folder")
        }
    }

    private fun FolderRole.toFolderType(): FolderType = when (this) {
        FolderRole.INBOX -> FolderType.INBOX
        FolderRole.SENT -> FolderType.SENT
        FolderRole.TRASH -> FolderType.TRASH
        FolderRole.ARCHIVE -> FolderType.ARCHIVE
        FolderRole.JUNK -> FolderType.SPAM
        FolderRole.DRAFTS -> FolderType.DRAFTS
        FolderRole.OTHER -> FolderType.REGULAR
    }

    private companion object {
        const val TAG = "TutaFolders"
    }
}
