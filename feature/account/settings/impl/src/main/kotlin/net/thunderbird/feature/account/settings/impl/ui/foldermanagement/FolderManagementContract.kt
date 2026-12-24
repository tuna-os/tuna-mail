package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.compose.runtime.Stable
import net.thunderbird.core.ui.contract.mvi.UnidirectionalViewModel
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter
import net.thunderbird.feature.mail.folder.api.RemoteFolder

internal interface FolderManagementContract {
    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    @Stable
    data class State(
        val isLoading: Boolean = true,
        val folders: List<RemoteFolder> = emptyList(),
        val canRename: Boolean = false,
        val canDelete: Boolean = false,
        val renameableFolderServerIds: Set<String> = emptySet(),
        val deletableFolderServerIds: Set<String> = emptySet(),
        val folderPathDelimiter: FolderPathDelimiter = FOLDER_DEFAULT_PATH_DELIMITER,
        val isUnsupported: Boolean = false,
        val isChanging: Boolean = false,
        val message: Message? = null,
    )

    sealed interface Event {
        data object OnBackPressed : Event
        data object Refresh : Event
        data class RenameFolder(val folder: RemoteFolder, val newName: String) : Event
        data class DeleteFolder(val folder: RemoteFolder) : Event
    }

    sealed interface Effect {
        data object NavigateBack : Effect
    }

    sealed interface Message {
        data object Working : Message
        data object Done : Message
        data object NotFound : Message
        data class Rejected(val reason: String) : Message
        data class Failed(val reason: String) : Message
        data object LoadFailed : Message
        data class RefreshFailed(val reason: String) : Message
        data object OperationUnavailable : Message
    }
}
