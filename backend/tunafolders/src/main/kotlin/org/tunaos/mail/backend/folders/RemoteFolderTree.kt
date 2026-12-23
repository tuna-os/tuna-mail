package org.tunaos.mail.backend.folders

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.updateFolders
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER

/**
 * Mirrors a [provider]'s folder tree into the store, and creates, renames and deletes folders in it. A folder's
 * server id is the provider's folder id; its name is its path from the top (`Parent/Child`). After each change the
 * tree is read again and mirrored, so the store holds what the provider made of the change.
 */
class RemoteFolderTree<F>(
    private val backendStorage: BackendStorage,
    private val provider: RemoteFolderProvider<F>,
) {
    @Volatile
    private var changeableFolderIds: Set<String>? = null

    /**
     * Whether [folderServerId] is changeable according to the provider's most recently mirrored tree, which the
     * store remembers across restarts. Before the first mirror no folder is.
     */
    fun isChangeable(folderServerId: String): Boolean {
        val folderIds = changeableFolderIds ?: loadChangeableFolderIds()?.also { changeableFolderIds = it }
        return folderIds != null && folderServerId in folderIds
    }

    private fun loadChangeableFolderIds(): Set<String>? =
        backendStorage.getExtraString(EXTRA_CHANGEABLE_FOLDER_IDS)
            ?.split(LIST_SEPARATOR)
            ?.filterTo(mutableSetOf()) { it.isNotEmpty() }

    /**
     * Makes the store's folders those in [folders], the provider's whole tree. One call at a time: a sync and the
     * folder management screen may both refresh the tree, and would otherwise both create a folder new to the store.
     */
    @Synchronized
    fun mirror(folders: List<F>) {
        val nodes = folders.map(provider::toNode)
        val nodesById = nodes.associateBy { it.id }
        val localIds = backendStorage.getFolderServerIds().toSet()
        val (existing, created) = nodes.partition { it.id in localIds }

        backendStorage.updateFolders {
            for (node in existing) {
                changeFolder(node.id, pathOf(node, nodesById), node.type)
            }
            createFolders(
                created.map { node ->
                    FolderInfo(
                        serverId = node.id,
                        name = pathOf(node, nodesById),
                        type = node.type,
                        folderPathDelimiter = FOLDER_DEFAULT_PATH_DELIMITER,
                    )
                },
            )
            deleteFolders((localIds - nodesById.keys).toList())
        }
        val changeableIds = nodes.filter { it.isChangeable }.mapTo(mutableSetOf()) { it.id }
        backendStorage.setExtraString(EXTRA_CHANGEABLE_FOLDER_IDS, changeableIds.joinToString(LIST_SEPARATOR))
        changeableFolderIds = changeableIds
        provider.onMirrored(folders)
    }

    /**
     * Creates the folder at [path] (`Parent/Child`; the parent must exist and be able to hold folders) and mirrors
     * the new tree. A folder already at [path] counts as created unless [mustCreate].
     */
    suspend fun create(
        path: String,
        mustCreate: Boolean,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> = try {
        createOrFind(path, mustCreate)
    } catch (e: MessagingException) {
        provider.onChangeFailed("create", e)
        creationFailure(e.message ?: "${provider.name} refused the folder")
    }

    private suspend fun createOrFind(
        path: String,
        mustCreate: Boolean,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> {
        val nodesById = provider.list().map(provider::toNode).associateBy { it.id }
        val nodesByPath = nodesById.values.groupBy { pathOf(it, nodesById) }
        val name = path.substringAfterLast(FOLDER_DEFAULT_PATH_DELIMITER)
        val parentPath = path.substringBeforeLast(FOLDER_DEFAULT_PATH_DELIMITER, missingDelimiterValue = "")
        val parentId = nodesByPath[parentPath]?.firstOrNull { it.canHoldChildren }?.id
            .takeIf { parentPath.isNotEmpty() }
        return when {
            path in nodesByPath || path in nodesById ->
                if (mustCreate) {
                    Outcome.failure(RemoteFolderCreationOutcome.Error.AlreadyExists)
                } else {
                    Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
                }

            name.isBlank() || (parentPath.isNotEmpty() && parentId == null) ->
                creationFailure("${provider.name} has no folder $parentPath for $name")

            else -> {
                provider.create(name, parentId)
                mirror(provider.list())
                Outcome.success(RemoteFolderCreationOutcome.Success.Created)
            }
        }
    }

    private fun creationFailure(reason: String) =
        Outcome.failure(RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder(reason))

    /**
     * Renames the folder [folderServerId] to the single name [newName], keeping its parent, and mirrors the tree
     * (the folders below it keep their ids and take the new path). A system folder is refused.
     */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        if (newName.isBlank() || FOLDER_DEFAULT_PATH_DELIMITER in newName) {
            Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected("Not a folder name: $newName"))
        } else {
            change("rename", folderServerId) { provider.rename(folderServerId, newName) }
        }

    /**
     * Deletes the folder [folderServerId], as the provider's own apps do, and mirrors the tree. A system folder is
     * refused.
     */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        change("delete", folderServerId) { provider.delete(folderServerId) }

    private suspend fun change(
        what: String,
        folderServerId: String,
        request: suspend () -> Unit,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> = try {
        val node = provider.list().map(provider::toNode).firstOrNull { it.id == folderServerId }
        when {
            node == null -> Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound)

            !node.isChangeable ->
                Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected("A system folder stays as it is"))

            else -> {
                request()
                mirror(provider.list())
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
            }
        }
    } catch (e: MessagingException) {
        provider.onChangeFailed(what, e)
        Outcome.failure(
            RemoteFolderChangeOutcome.Error.Failed(e.message ?: "${provider.name} refused to $what the folder"),
        )
    }

    /**
     * The path of [node] from the top. The walk up ends at a folder without a parent, at a parent that is not in the
     * tree, or, in a parent loop, before the first folder it would name twice: with A in B and B in A, A is `B/A`
     * and B is `A/B`.
     */
    private fun pathOf(node: RemoteFolderNode, nodesById: Map<String, RemoteFolderNode>): String {
        val names = ArrayDeque<String>()
        val seen = mutableSetOf<String>()
        var current: RemoteFolderNode? = node
        while (current != null && seen.add(current.id)) {
            names.addFirst(current.label)
            current = current.parentId?.let(nodesById::get)
        }
        return names.joinToString(FOLDER_DEFAULT_PATH_DELIMITER)
    }

    private companion object {
        const val EXTRA_CHANGEABLE_FOLDER_IDS = "changeableFolderIds"
        const val LIST_SEPARATOR = "\n"
    }
}
