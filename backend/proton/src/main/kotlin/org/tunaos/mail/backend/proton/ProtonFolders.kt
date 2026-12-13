package org.tunaos.mail.backend.proton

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
import org.tunaos.proton.ProtonFolder
import org.tunaos.proton.ProtonFolderKind
import org.tunaos.proton.ProtonFolderRole

/** Proton's well-known system label ids. */
internal object ProtonFolderIds {
    const val INBOX = "0"
    const val TRASH = "3"
    const val SPAM = "4"
    const val ALL_MAIL = "5"
    const val ARCHIVE = "6"
    const val SENT = "7"
    const val DRAFTS = "8"
    const val STARRED = "10"
}

/**
 * Mirrors Proton's folder rows into the local folder list: system folders, user folders and user
 * labels. A label is a tag, so a message can sit in a label folder and in its real folder at
 * once; Proton keeps the message id either way.
 */
internal class ProtonFolderList(
    private val backendStorage: BackendStorage,
    private val api: ProtonApi,
) {
    fun refresh(): FolderPathDelimiter {
        val folders = protonCall { api.sync(limit = 1, folder = ProtonFolderIds.INBOX).folders }
        RemoteFolderTree.mirror(backendStorage, folders.map { it.toNode() })
        recordLabelIds(folders)
        return FOLDER_DEFAULT_PATH_DELIMITER
    }

    /**
     * Creates a user folder at [path] (`Parent/Child`; the parent must be a user folder) and
     * mirrors the new list. A folder or label already at [path] counts as created unless
     * [mustCreate].
     */
    suspend fun create(path: String, mustCreate: Boolean): Outcome<Success, Error> {
        var latest: List<ProtonFolder> = emptyList()
        return RemoteFolderTree.create(
            storage = backendStorage,
            path = path,
            mustCreate = mustCreate,
            list = { listFolders().also { latest = it }.map { it.toNode() } },
            create = { name, parentId -> protonSuspendCall { api.createFolder(name, parentId) } },
            logger = Log,
            afterMirror = { recordLabelIds(latest) },
        )
    }

    /**
     * Renames the user folder or label [folderServerId] to the single name [newName] and mirrors the list (its
     * subfolders keep their ids and take the new path).
     */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        var latest: List<ProtonFolder> = emptyList()
        return RemoteFolderTree.rename(
            storage = backendStorage,
            folderServerId = folderServerId,
            newName = newName,
            list = { listFolders().also { latest = it }.map { it.toNode() } },
            rename = { id, name -> protonSuspendCall { api.renameFolder(id, name) } },
            logger = Log,
            afterMirror = { recordLabelIds(latest) },
        )
    }

    /** Deletes the user folder or label [folderServerId] (its mail stays in All Mail) and mirrors the list. */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        var latest: List<ProtonFolder> = emptyList()
        return RemoteFolderTree.delete(
            storage = backendStorage,
            folderServerId = folderServerId,
            list = { listFolders().also { latest = it }.map { it.toNode() } },
            delete = { id -> protonSuspendCall { api.deleteFolder(id) } },
            logger = Log,
            afterMirror = { recordLabelIds(latest) },
        )
    }

    /** The folders that are user labels, as of the last refresh. */
    fun labelIds(): Set<String> {
        val stored = backendStorage.getExtraString(EXTRA_LABEL_IDS) ?: return emptySet()
        return stored.split(LIST_SEPARATOR).filter { it.isNotEmpty() }.toSet()
    }

    private suspend fun listFolders(): List<ProtonFolder> =
        protonSuspendCall { api.sync(limit = 1, folder = ProtonFolderIds.INBOX).folders }

    private fun recordLabelIds(remoteFolders: List<ProtonFolder>) {
        val labelIds = remoteFolders.filter { it.kind == ProtonFolderKind.LABEL }.map { it.id }
        backendStorage.setExtraString(EXTRA_LABEL_IDS, labelIds.joinToString(LIST_SEPARATOR))
    }

    private fun ProtonFolder.toNode(): RemoteFolderNode = RemoteFolderNode(
        id = id,
        parentId = parent.takeIf { it.isNotEmpty() },
        label = label,
        type = folderType,
        changeable = kind != ProtonFolderKind.SYSTEM,
        canHoldChildren = kind == ProtonFolderKind.FOLDER,
    )

    private val ProtonFolder.folderType: FolderType
        get() = when (role) {
            ProtonFolderRole.INBOX -> FolderType.INBOX

            ProtonFolderRole.DRAFTS -> FolderType.DRAFTS

            ProtonFolderRole.SENT -> FolderType.SENT

            ProtonFolderRole.ARCHIVE -> FolderType.ARCHIVE

            ProtonFolderRole.JUNK -> FolderType.SPAM

            ProtonFolderRole.TRASH -> FolderType.TRASH

            ProtonFolderRole.STARRED,
            ProtonFolderRole.OTHER,
            -> FolderType.REGULAR
        }

    companion object {
        const val EXTRA_LABEL_IDS = "protonLabelIds"
        private const val LIST_SEPARATOR = "\n"
    }
}
