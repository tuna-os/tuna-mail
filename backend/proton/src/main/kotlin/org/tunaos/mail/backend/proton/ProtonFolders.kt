package org.tunaos.mail.backend.proton

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.mail.FolderType
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.legacy.logging.Log
import org.tunaos.mail.backend.folders.RemoteFolderNode
import org.tunaos.mail.backend.folders.RemoteFolderProvider
import org.tunaos.mail.backend.folders.RemoteFolderTree
import org.tunaos.proton.ProtonFolder
import org.tunaos.proton.ProtonFolderKind
import org.tunaos.proton.ProtonFolderRole

private const val TAG = "ProtonFolderList"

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
 * once; Proton keeps the message id either way. The mirroring itself is [RemoteFolderTree]'s.
 */
internal class ProtonFolderList(
    private val backendStorage: BackendStorage,
    private val api: ProtonApi,
) {
    private val provider = Provider()
    private val tree = RemoteFolderTree(backendStorage, provider)

    fun refresh() {
        tree.mirror(protonCall { provider.list() })
    }

    fun isChangeable(folderServerId: String): Boolean = tree.isChangeable(folderServerId)

    /**
     * Creates a user folder at [path] (`Parent/Child`; the parent must be a user folder). A folder or label already
     * at [path] counts as created unless [mustCreate].
     */
    suspend fun create(
        path: String,
        mustCreate: Boolean,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> = tree.create(path, mustCreate)

    /** Renames the user folder or label [folderServerId] to the single name [newName]. */
    suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        tree.rename(folderServerId, newName)

    /** Deletes the user folder or label [folderServerId] (its mail stays in All Mail). */
    suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> = tree.delete(folderServerId)

    /** The folders that are user labels, as of the last refresh. */
    fun labelIds(): Set<String> {
        val stored = backendStorage.getExtraString(EXTRA_LABEL_IDS) ?: return emptySet()
        return stored.split(LIST_SEPARATOR).filter { it.isNotEmpty() }.toSet()
    }

    private inner class Provider : RemoteFolderProvider<ProtonFolder> {
        override val name = "Proton"

        override suspend fun list(): List<ProtonFolder> =
            protonSuspendCall { api.sync(limit = 1, folder = ProtonFolderIds.INBOX).folders }

        override suspend fun create(name: String, parentId: String?) {
            protonSuspendCall { api.createFolder(name, parentId) }
        }

        override suspend fun rename(id: String, name: String) {
            protonSuspendCall { api.renameFolder(id, name) }
        }

        override suspend fun delete(id: String) = protonSuspendCall { api.deleteFolder(id) }

        /** Labels can be renamed and deleted like user folders, but only a user folder can hold others. */
        override fun toNode(folder: ProtonFolder) = RemoteFolderNode(
            id = folder.id,
            parentId = folder.parent.takeIf { it.isNotEmpty() },
            label = folder.label,
            type = folder.folderType,
            isChangeable = folder.kind != ProtonFolderKind.SYSTEM,
            canHoldChildren = folder.kind == ProtonFolderKind.FOLDER,
        )

        override fun onMirrored(folders: List<ProtonFolder>) {
            val labelIds = folders.filter { it.kind == ProtonFolderKind.LABEL }.map { it.id }
            backendStorage.setExtraString(EXTRA_LABEL_IDS, labelIds.joinToString(LIST_SEPARATOR))
        }

        override fun onChangeFailed(what: String, cause: MessagingException) {
            Log.w(TAG, cause, "Could not $what a Proton folder")
        }
    }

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

    private companion object {
        const val EXTRA_LABEL_IDS = "protonLabelIds"
        const val LIST_SEPARATOR = "\n"
    }
}
