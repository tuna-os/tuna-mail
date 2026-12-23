package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderListRefresher
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.ui.contract.mvi.BaseViewModel
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Effect
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Event
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Message
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.State
import net.thunderbird.feature.mail.folder.api.RemoteFolder
import net.thunderbird.feature.mail.folder.api.data.FolderError
import net.thunderbird.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

internal class FolderManagementViewModel(
    private val accountId: AccountId,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val remoteFolderRenamerFactory: RemoteFolderRenamer.Factory,
    private val remoteFolderDeleterFactory: RemoteFolderDeleter.Factory,
    private val remoteFolderListRefresher: RemoteFolderListRefresher,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), FolderManagementContract.ViewModel {

    private var remoteFolderRenamer: RemoteFolderRenamer? = null
    private var remoteFolderDeleter: RemoteFolderDeleter? = null

    init {
        viewModelScope.launch {
            resolveCapabilities()
            loadInitialFolders()
        }
    }

    private suspend fun resolveCapabilities() {
        // Creating the backend may open the message database.
        val (renamer, deleter) = withContext(ioDispatcher) {
            remoteFolderRenamerFactory.create(accountId) to remoteFolderDeleterFactory.create(accountId)
        }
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

            is Event.Refresh -> {
                if (!state.value.isLoading && !state.value.isChanging) {
                    viewModelScope.launch { refreshFolders() }
                }
            }

            is Event.RenameFolder -> renameFolder(event.folder, event.newName)

            is Event.DeleteFolder -> deleteFolder(event.folder)
        }
    }

    private fun renameFolder(folder: RemoteFolder, newName: String) {
        if (state.value.isChanging) return

        val renamer = remoteFolderRenamer
        when {
            renamer?.isRenameSupported != true ->
                updateState { state -> state.copy(message = Message.OperationUnavailable) }

            folder.serverId in state.value.renameableFolderServerIds ->
                beginChange { renamer.rename(folder.serverId, newName) }
        }
    }

    private fun deleteFolder(folder: RemoteFolder) {
        if (state.value.isChanging) return

        val deleter = remoteFolderDeleter
        when {
            deleter?.isDeleteSupported != true ->
                updateState { state -> state.copy(message = Message.OperationUnavailable) }

            folder.serverId in state.value.deletableFolderServerIds ->
                beginChange { deleter.delete(folder.serverId) }
        }
    }

    private fun beginChange(
        change: suspend () -> Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>,
    ) {
        updateState { state -> state.copy(isChanging = true, message = Message.Working) }
        viewModelScope.launch {
            try {
                // Once the server accepted the change the store has to follow, even if the screen is closed meanwhile.
                val outcome = withContext(NonCancellable) { change() }
                showOutcome(outcome)
            } finally {
                // The outcome already ended the change; this only does so after an exception or cancellation.
                updateState { state ->
                    state.copy(
                        isChanging = false,
                        message = state.message.takeUnless { it == Message.Working },
                    )
                }
            }
        }
    }

    private suspend fun showOutcome(
        outcome: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>,
    ) {
        when (outcome) {
            is Outcome.Success -> showFolders(readFolders(), message = Message.Done)

            is Outcome.Failure -> updateState { state ->
                state.copy(isChanging = false, message = outcome.error.toMessage())
            }
        }
    }

    /**
     * Shows the stored folders. When none of them can be changed, the store may not know yet which ones can (nothing
     * was mirrored since the app learned to remember it), so the server is asked too.
     */
    private suspend fun loadInitialFolders() {
        val stored = readFolders()
        if (!state.value.isUnsupported && stored is Outcome.Success && stored.data.hasNoChangeableFolder) {
            updateState { state -> state.copy(folders = stored.data.folders) }
            refreshFolders()
        } else {
            showFolders(stored, message = null)
        }
    }

    /** Updates the store from the server, then shows what it holds, also when the server could not be asked. */
    private suspend fun refreshFolders() {
        updateState { state ->
            state.copy(
                isLoading = true,
                renameableFolderServerIds = emptySet(),
                deletableFolderServerIds = emptySet(),
                message = null,
            )
        }
        val message = when (val outcome = remoteFolderListRefresher.refresh(accountId)) {
            is Outcome.Success -> null
            is Outcome.Failure -> Message.RefreshFailed(outcome.error.reason)
        }
        showFolders(readFolders(), message)
    }

    /**
     * Reads the folders the store holds now. A folder's name is its path, so renaming or deleting one folder also
     * changes the folders below it; the backend has mirrored all of that into the store when it reports success.
     */
    private suspend fun readFolders(): Outcome<StoredFolders, FolderError> =
        when (val outcome = remoteFolderQueryRepository.getAllByAccountId(accountId)) {
            is Outcome.Success -> Outcome.success(withContext(ioDispatcher) { withChangeability(outcome.data) })
            is Outcome.Failure -> outcome
        }

    private fun withChangeability(folders: List<RemoteFolder>): StoredFolders {
        val renamer = remoteFolderRenamer?.takeIf { it.isRenameSupported }
        val deleter = remoteFolderDeleter?.takeIf { it.isDeleteSupported }
        val serverIds = folders.map { it.serverId }
        return StoredFolders(
            folders = folders,
            renameableServerIds = serverIds.filterTo(mutableSetOf()) { renamer?.canRename(it) == true },
            deletableServerIds = serverIds.filterTo(mutableSetOf()) { deleter?.canDelete(it) == true },
        )
    }

    /** Ends loading or changing: shows [stored] with [message], or that the folders could not be read. */
    private fun showFolders(stored: Outcome<StoredFolders, FolderError>, message: Message?) {
        updateState { state ->
            when (stored) {
                is Outcome.Success -> state.copy(
                    isLoading = false,
                    folders = stored.data.folders,
                    renameableFolderServerIds = stored.data.renameableServerIds,
                    deletableFolderServerIds = stored.data.deletableServerIds,
                    isChanging = false,
                    message = message,
                )

                is Outcome.Failure -> state.copy(
                    isLoading = false,
                    renameableFolderServerIds = emptySet(),
                    deletableFolderServerIds = emptySet(),
                    isChanging = false,
                    message = Message.LoadFailed,
                )
            }
        }
    }

    private class StoredFolders(
        val folders: List<RemoteFolder>,
        val renameableServerIds: Set<String>,
        val deletableServerIds: Set<String>,
    ) {
        val hasNoChangeableFolder: Boolean get() = renameableServerIds.isEmpty() && deletableServerIds.isEmpty()
    }
}

private fun RemoteFolderChangeOutcome.Error.toMessage(): Message = when (this) {
    RemoteFolderChangeOutcome.Error.NotFound -> Message.NotFound
    is RemoteFolderChangeOutcome.Error.Rejected -> Message.Rejected(reason)
    is RemoteFolderChangeOutcome.Error.Failed -> Message.Failed(reason)
}
