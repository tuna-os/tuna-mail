package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome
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
            resolveCapabilities()
        }
        viewModelScope.launch {
            loadFolders()
        }
    }

    private suspend fun resolveCapabilities() {
        val renamer = remoteFolderRenamerFactory.create(accountId)
        val deleter = remoteFolderDeleterFactory.create(accountId)
        remoteFolderRenamer = renamer
        remoteFolderDeleter = deleter
        updateState { state ->
            state.copy(
                canRename = renamer.isRenameSupported,
                canDelete = deleter.isDeleteSupported,
                isUnsupported = !renamer.isRenameSupported && !deleter.isDeleteSupported,
            )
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
            showOutcome(renamer.rename(folder.serverId, newName))
        }
    }

    private fun deleteFolder(folder: RemoteFolder) {
        val deleter = remoteFolderDeleter
        if (deleter?.isDeleteSupported != true) {
            updateState { state -> state.copy(message = Message.OperationUnavailable) }
            return
        }

        viewModelScope.launch {
            showOutcome(deleter.delete(folder.serverId))
        }
    }

    private suspend fun showOutcome(
        outcome: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>,
    ) {
        when (outcome) {
            is Outcome.Success -> queryFolders(successMessage = Message.Done)
            is Outcome.Failure -> updateState { state -> state.copy(message = outcome.error.toMessage()) }
        }
    }

    private suspend fun loadFolders() {
        updateState { state -> state.copy(isLoading = true, message = null) }
        queryFolders(successMessage = null)
    }

    /**
     * Shows the folders the store holds now. A folder's name is its path, so renaming or deleting one folder also
     * changes the folders below it; the backend has mirrored all of that into the store when it reports success.
     */
    private suspend fun queryFolders(successMessage: Message?) {
        remoteFolderQueryRepository.getAllByAccountId(accountId).handle(
            onSuccess = { folders ->
                updateState { state -> state.copy(isLoading = false, folders = folders, message = successMessage) }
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
