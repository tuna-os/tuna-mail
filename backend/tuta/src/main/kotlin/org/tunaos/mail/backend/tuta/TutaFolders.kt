package org.tunaos.mail.backend.tuta

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.mail.FolderType
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome.Error
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome.Success
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter
import net.thunderbird.legacy.logging.Log
import org.tunaos.mail.backend.folders.RemoteFolderNode
import org.tunaos.mail.backend.folders.RemoteFolderTree
import org.tunaos.tuta.Folder
import org.tunaos.tuta.FolderRole

/**
 * Mirrors Tuta's folder tree into the store and caches each folder's [FolderRole] for Tuta-specific commands.
 */
internal class TutaFolders(
    private val backendStorage: BackendStorage,
    private val connection: TutaConnection,
) {
    @Volatile
    private var roles: Map<String, FolderRole> = emptyMap()

    fun refreshFolderList(): FolderPathDelimiter {
        val folders = connection.call { sync(it, folder = null, limit = 1, offset = 0) }.folders
        remember(folders)
        RemoteFolderTree.mirror(backendStorage, folders.map { it.toNode() })
        return FOLDER_DEFAULT_PATH_DELIMITER
    }

    /**
     * Creates the folder at [path] (`Parent/Child`; the parent must exist) and mirrors the new tree. A folder already
     * at [path] counts as created unless [mustCreate].
     */
    suspend fun create(path: String, mustCreate: Boolean): Outcome<Success, Error> {
        var latest: List<Folder> = emptyList()
        return RemoteFolderTree.create(
            storage = backendStorage,
            path = path,
            mustCreate = mustCreate,
            list = { fetchFolders().also { latest = it }.map { it.toNode() } },
            create = { name, parentId -> connection.suspendCall { createFolder(it, name, parentId) } },
            logger = Log,
            afterMirror = { remember(latest) },
        )
    }

    /**
     * Renames the custom folder [folderServerId] to the single name [newName], keeping its parent, and mirrors the
     * tree (its subfolders keep their ids and take the new path).
     */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        var latest: List<Folder> = emptyList()
        return RemoteFolderTree.rename(
            storage = backendStorage,
            folderServerId = folderServerId,
            newName = newName,
            list = { fetchFolders().also { latest = it }.map { it.toNode() } },
            rename = { id, name -> connection.suspendCall { renameFolder(it, id, name) } },
            logger = Log,
            afterMirror = { remember(latest) },
        )
    }

    /**
     * Deletes the custom folder [folderServerId] as Tuta's apps do (Tuta trashes a folder that holds mail) and
     * mirrors the tree.
     */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        var latest: List<Folder> = emptyList()
        return RemoteFolderTree.delete(
            storage = backendStorage,
            folderServerId = folderServerId,
            list = { fetchFolders().also { latest = it }.map { it.toNode() } },
            delete = { id -> connection.suspendCall { deleteFolder(it, id) } },
            logger = Log,
            afterMirror = { remember(latest) },
        )
    }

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

    private suspend fun fetchFolders(): List<Folder> =
        connection.suspendCall { sync(it, folder = null, limit = 1, offset = 0) }.folders

    private fun Folder.toNode(): RemoteFolderNode = RemoteFolderNode(
        id = id,
        parentId = parent?.takeIf { it.isNotEmpty() },
        label = label,
        type = role.toFolderType(),
        changeable = role == FolderRole.OTHER,
        canHoldChildren = true,
    )

    private fun FolderRole.toFolderType(): FolderType = when (this) {
        FolderRole.INBOX -> FolderType.INBOX
        FolderRole.SENT -> FolderType.SENT
        FolderRole.TRASH -> FolderType.TRASH
        FolderRole.ARCHIVE -> FolderType.ARCHIVE
        FolderRole.JUNK -> FolderType.SPAM
        FolderRole.DRAFTS -> FolderType.DRAFTS
        FolderRole.OTHER -> FolderType.REGULAR
    }
}
