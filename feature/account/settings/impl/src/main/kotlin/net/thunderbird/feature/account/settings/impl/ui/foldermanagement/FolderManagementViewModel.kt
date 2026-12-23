package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.handle
import net.thunderbird.core.ui.contract.mvi.BaseViewModel
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Effect
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Event
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Message
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.State
import net.thunderbird.feature.mail.folder.api.RemoteFolder
import net.thunderbird.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

internal class FolderManagementViewModel(
    private val accountId: AccountId,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val remoteFolderRenamerFactory: RemoteFolderRenamer.Factory,
    private val remoteFolderDeleterFactory: RemoteFolderDeleter.Factory,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), FolderManagementContract.ViewModel {

    private var remoteFolderRenamer: RemoteFolderRenamer? = null
    private var remoteFolderDeleter: RemoteFolderDeleter? = null

    init {
        viewModelScope.launch {
            remoteFolderRenamer = remoteFolderRenamerFactory.create(accountId)
            updateState { state -> state.copy(canRename = remoteFolderRenamer?.isRenameSupported == true) }
        }
        viewModelScope.launch {
            remoteFolderDeleter = remoteFolderDeleterFactory.create(accountId)
            updateState { state -> state.copy(canDelete = remoteFolderDeleter?.isDeleteSupported == true) }
        }
        viewModelScope.launch {
            loadFolders()
        }
    }

    override fun event(event: Event) {
        when (event) {
            is Event.OnBackPressed -> emitEffect(Effect.NavigateBack)
            is Event.Refresh -> viewModelScope.launch { loadFolders() }
            is Event.RenameFolder -> renameFolder(event.folder, event.newName)
            is Event.DeleteFolder -> deleteFolder(event.folder)
        }
    }

    private fun renameFolder(folder: RemoteFolder, newName: String) {
        val renamer = remoteFolderRenamer
        if (renamer?.isRenameSupported != true) {
            updateState { state -> state.copy(message = Message.OperationUnavailable) }
            return
        }

        viewModelScope.launch {
            renamer.rename(folder.serverId, newName).handle(
                onSuccess = {
                    updateState { state ->
                        state.copy(
                            folders = state.folders.map { currentFolder ->
                                if (currentFolder.id == folder.id) currentFolder.copy(name = newName) else currentFolder
                            },
                            message = Message.Done,
                        )
                    }
                },
                onFailure = { error ->
                    updateState { state -> state.copy(message = error.toMessage()) }
                },
            )
        }
    }

    private fun deleteFolder(folder: RemoteFolder) {
        val deleter = remoteFolderDeleter
        if (deleter?.isDeleteSupported != true) {
            updateState { state -> state.copy(message = Message.OperationUnavailable) }
            return
        }

        viewModelScope.launch {
            deleter.delete(folder.serverId).handle(
                onSuccess = {
                    updateState { state ->
                        state.copy(
                            folders = state.folders.filterNot { it.id == folder.id },
                            message = Message.Done,
                        )
                    }
                },
                onFailure = { error ->
                    updateState { state -> state.copy(message = error.toMessage()) }
                },
            )
        }
    }

    private suspend fun loadFolders() {
        updateState { state -> state.copy(isLoading = true, message = null) }
        remoteFolderQueryRepository.getAllByAccountId(accountId).handle(
            onSuccess = { folders ->
                updateState { state -> state.copy(isLoading = false, folders = folders) }
            },
            onFailure = {
                updateState { state -> state.copy(isLoading = false, message = Message.LoadFailed) }
            },
        )
    }

    private fun RemoteFolderChangeOutcome.Error.toMessage(): Message = when (this) {
        RemoteFolderChangeOutcome.Error.NotFound -> Message.NotFound
        is RemoteFolderChangeOutcome.Error.Rejected -> Message.Rejected(reason)
        is RemoteFolderChangeOutcome.Error.Failed -> Message.Failed(reason)
    }
}
