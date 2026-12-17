package org.tunaos.mail.backend.folders

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.updateFolders
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER

/**
 * Mirrors a remote folder tree into [BackendStorage] and runs provider-neutral create, rename and delete flows.
 *
 * Paths join labels from root to leaf with [FOLDER_DEFAULT_PATH_DELIMITER]. Walking parents stops at a `null` or
 * missing parent, or when a folder id has already been visited so a parent loop cannot repeat segments.
 */
object RemoteFolderTree {
    private const val TAG = "RemoteFolderTree"

    /**
     * Builds the full path (`Parent/Child`) of [node] by following [RemoteFolderNode.parentId] through [byId].
     *
     * A missing parent or an already-visited folder id ends the walk, so a parent loop produces each visited segment
     * once instead of repeating or looping forever.
     */
    fun pathOf(
        node: RemoteFolderNode,
        byId: Map<String, RemoteFolderNode>,
    ): String {
        val names = ArrayDeque<String>()
        val seen = mutableSetOf<String>()
        var current: RemoteFolderNode? = node
        while (current != null && seen.add(current.id)) {
            names.addFirst(current.label)
            current = current.parentId?.let(byId::get)
        }
        return names.joinToString(FOLDER_DEFAULT_PATH_DELIMITER)
    }

    /**
     * Mirrors [nodes] into [storage], updating existing folders, creating missing ones and deleting local folders
     * that are no longer in [nodes].
     */
    fun mirror(
        storage: BackendStorage,
        nodes: List<RemoteFolderNode>,
    ) {
        val byId = nodes.associateBy { it.id }
        val remote = nodes.map { node ->
            FolderInfo(
                serverId = node.id,
                name = pathOf(node, byId),
                type = node.type,
                folderPathDelimiter = FOLDER_DEFAULT_PATH_DELIMITER,
            )
        }
        val localIds = storage.getFolderServerIds().toSet()
        val (existing, created) = remote.partition { it.serverId in localIds }

        storage.updateFolders {
            existing.forEach { changeFolder(it.serverId, it.name, it.type) }
            createFolders(created)
            deleteFolders((localIds - byId.keys).toList())
        }
    }

    /**
     * Creates a folder at [path] (`Parent/Child`; the parent must exist and be able to hold children) and mirrors
     * the resulting tree into [storage]. A folder already at [path] succeeds unless [mustCreate].
     */
    suspend fun create(
        storage: BackendStorage,
        path: String,
        mustCreate: Boolean,
        list: suspend () -> List<RemoteFolderNode>,
        create: suspend (name: String, parentId: String?) -> Unit,
        logger: Logger? = null,
        afterMirror: (List<RemoteFolderNode>) -> Unit = {},
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> = try {
        createOrFind(
            storage = storage,
            path = path,
            mustCreate = mustCreate,
            list = list,
            create = create,
            afterMirror = afterMirror,
        )
    } catch (e: MessagingException) {
        logger?.warn(tag = TAG, throwable = e) { "Could not create remote folder" }
        Outcome.failure(
            RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder(
                e.message ?: "Server refused the folder",
            ),
        )
    }

    /**
     * Renames the changeable folder [folderServerId] to the single name [newName], keeping its parent, and mirrors
     * the updated tree into [storage] (its subfolders keep their ids and take the new path).
     */
    suspend fun rename(
        storage: BackendStorage,
        folderServerId: String,
        newName: String,
        list: suspend () -> List<RemoteFolderNode>,
        rename: suspend (id: String, name: String) -> Unit,
        logger: Logger? = null,
        afterMirror: (List<RemoteFolderNode>) -> Unit = {},
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        if (newName.isBlank() || FOLDER_DEFAULT_PATH_DELIMITER in newName) {
            return Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected("Not a folder name: $newName"))
        }
        return change(what = "rename", logger = logger) {
            val error = checkChangeable(folderServerId = folderServerId, list = list)
            if (error != null) {
                Outcome.failure(error)
            } else {
                rename(folderServerId, newName)
                refreshMirror(storage = storage, list = list, afterMirror = afterMirror)
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
            }
        }
    }

    /**
     * Deletes the changeable folder [folderServerId] and mirrors the updated tree into [storage].
     */
    suspend fun delete(
        storage: BackendStorage,
        folderServerId: String,
        list: suspend () -> List<RemoteFolderNode>,
        delete: suspend (id: String) -> Unit,
        logger: Logger? = null,
        afterMirror: (List<RemoteFolderNode>) -> Unit = {},
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        change(what = "delete", logger = logger) {
            val error = checkChangeable(folderServerId = folderServerId, list = list)
            if (error != null) {
                Outcome.failure(error)
            } else {
                delete(folderServerId)
                refreshMirror(storage = storage, list = list, afterMirror = afterMirror)
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
            }
        }

    private suspend fun createOrFind(
        storage: BackendStorage,
        path: String,
        mustCreate: Boolean,
        list: suspend () -> List<RemoteFolderNode>,
        create: suspend (name: String, parentId: String?) -> Unit,
        afterMirror: (List<RemoteFolderNode>) -> Unit,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> {
        val nodes = list()
        val byId = nodes.associateBy { it.id }
        val name = path.substringAfterLast(FOLDER_DEFAULT_PATH_DELIMITER)
        val parentPath = path.substringBeforeLast(FOLDER_DEFAULT_PATH_DELIMITER, missingDelimiterValue = "")
        val parentId = parentPath.takeIf { it.isNotEmpty() }?.let { wanted ->
            nodes.firstOrNull { it.canHoldChildren && pathOf(it, byId) == wanted }?.id
        }
        return when {
            path in byId || nodes.any { pathOf(it, byId) == path } ->
                if (mustCreate) {
                    Outcome.failure(RemoteFolderCreationOutcome.Error.AlreadyExists)
                } else {
                    Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
                }

            name.isBlank() || (parentPath.isNotEmpty() && parentId == null) ->
                Outcome.failure(
                    RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder(
                        "No folder $parentPath for $name",
                    ),
                )

            else -> {
                create(name, parentId)
                refreshMirror(storage = storage, list = list, afterMirror = afterMirror)
                Outcome.success(RemoteFolderCreationOutcome.Success.Created)
            }
        }
    }

    private suspend fun change(
        what: String,
        logger: Logger?,
        block: suspend () -> Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> = try {
        block()
    } catch (e: MessagingException) {
        logger?.warn(tag = TAG, throwable = e) { "Could not $what remote folder" }
        Outcome.failure(
            RemoteFolderChangeOutcome.Error.Failed(e.message ?: "Server refused to $what the folder"),
        )
    }

    private suspend fun checkChangeable(
        folderServerId: String,
        list: suspend () -> List<RemoteFolderNode>,
    ): RemoteFolderChangeOutcome.Error? {
        val node = list().firstOrNull { it.id == folderServerId }
        return when {
            node == null -> RemoteFolderChangeOutcome.Error.NotFound
            !node.changeable -> RemoteFolderChangeOutcome.Error.Rejected("A system folder stays as it is")
            else -> null
        }
    }

    private suspend fun refreshMirror(
        storage: BackendStorage,
        list: suspend () -> List<RemoteFolderNode>,
        afterMirror: (List<RemoteFolderNode>) -> Unit,
    ) {
        val nodes = list()
        mirror(storage = storage, nodes = nodes)
        afterMirror(nodes)
    }
}
