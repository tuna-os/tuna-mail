package net.thunderbird.app.common.feature.mail

import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome

internal object NoOpRemoteFolderRenamer : RemoteFolderRenamer {
    override val isRenameSupported: Boolean = false

    override fun canRename(folderServerId: String): Boolean = false

    override suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected("Folder renaming is not supported"))
}

internal object NoOpRemoteFolderDeleter : RemoteFolderDeleter {
    override val isDeleteSupported: Boolean = false

    override fun canDelete(folderServerId: String): Boolean = false

    override suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected("Folder deletion is not supported"))
}
