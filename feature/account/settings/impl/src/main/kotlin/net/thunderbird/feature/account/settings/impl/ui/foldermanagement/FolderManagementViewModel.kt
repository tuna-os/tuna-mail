package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.lifecycle.viewModelScope
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderListRefresher
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.ui.contract.mvi.BaseViewModel
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Effect
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Event
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Message
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.State
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter
import net.thunderbird.feature.mail.folder.api.RemoteFolder
import net.thunderbird.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

private const val TAG = "FolderManagementViewModel"

internal class FolderManagementViewModel(
    private val accountId: AccountId,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val remoteFolderRenamerFactory: RemoteFolderRenamer.Factory,
    private val remoteFolderDeleterFactory: RemoteFolderDeleter.Factory,
    private val remoteFolderListRefresher: RemoteFolderListRefresher,
    private val logger: Logger,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), FolderManagementContract.ViewModel {

    private var remoteFolderRenamer: RemoteFolderRenamer? = null
    private var remoteFolderDeleter: RemoteFolderDeleter? = null

    init {
        viewModelScope.launch {
            if (resolveCapabilities()) loadInitialFolders() else showFolders(stored = null, message = null)
        }
    }

    /** Returns false when the account or its backend cannot be resolved, e.g. because the account was removed. */
    private suspend fun resolveCapabilities(): Boolean {
        val (renamer, deleter) = callBackend(onFailure = { null }) {
            remoteFolderRenamerFactory.create(accountId) to remoteFolderDeleterFactory.create(accountId)
        } ?: return false
        remoteFolderRenamer = renamer
        remoteFolderDeleter = deleter
        updateState { state ->
            state.copy(
                canRename = renamer.isRenameSupported,
                canDelete = deleter.isDeleteSupported,
                isUnsupported = !renamer.isRenameSupported && !deleter.isDeleteSupported,
            )
        }
        return true
    }

    /**
     * Runs [block], which uses the account's backend or store and may block, off the main thread. Any failure goes to
     * [onFailure]: the account can be removed at any time, and what its backend and store throw then is not specified.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> callBackend(onFailure: (Exception) -> T, block: suspend () -> T): T =
        withContext(ioDispatcher) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error(TAG, e) { "Could not use the backend of account $accountId" }
                onFailure(e)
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
                val outcome = withContext(NonCancellable) {
                    callBackend(
                        onFailure = { e ->
                            Outcome.failure(RemoteFolderChangeOutcome.Error.Failed(e.message ?: "Unknown error"))
                        },
                        block = change,
                    )
                }
                when (outcome) {
                    is Outcome.Success -> showFolders(readFolders(), message = Message.Done)

                    is Outcome.Failure -> updateState { state ->
                        state.copy(isChanging = false, message = outcome.error.toMessage())
                    }
                }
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

    /**
     * Shows the stored folders. When none of them can be changed, the store may not know yet which ones can (nothing
     * was mirrored since the app learned to remember it), so the server is asked too.
     */
    private suspend fun loadInitialFolders() {
        val stored = readFolders()
        if (!state.value.isUnsupported && stored != null && stored.hasNoChangeableFolder) {
            updateState { state -> state.copy(folders = stored.folders) }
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
        // Opening the screen may have failed to resolve the backend.
        if (remoteFolderRenamer == null && !resolveCapabilities()) {
            showFolders(stored = null, message = null)
            return
        }
        val message = when (val outcome = remoteFolderListRefresher.refresh(accountId)) {
            is Outcome.Success -> null
            is Outcome.Failure -> Message.RefreshFailed(outcome.error.reason)
        }
        showFolders(readFolders(), message)
    }

    /**
     * Reads the folders the store holds now, or null when that fails. A folder's name is its path, so renaming or
     * deleting one folder also changes the folders below it; the backend has mirrored all of that into the store when
     * it reports success.
     */
    private suspend fun readFolders(): StoredFolders? = callBackend(onFailure = { null }) {
        when (val outcome = remoteFolderQueryRepository.getAllByAccountId(accountId)) {
            is Outcome.Success -> withChangeability(outcome.data)
            is Outcome.Failure -> null
        }
    }

    private fun withChangeability(folders: List<RemoteFolder>): StoredFolders {
        val renamer = remoteFolderRenamer?.takeIf { it.isRenameSupported }
        val deleter = remoteFolderDeleter?.takeIf { it.isDeleteSupported }
        val serverIds = folders.map { it.serverId }
        return StoredFolders(
            folders = folders,
            renameableServerIds = serverIds.filterTo(mutableSetOf()) { renamer?.canRename(it) == true },
            deletableServerIds = serverIds.filterTo(mutableSetOf()) { deleter?.canDelete(it) == true },
            folderPathDelimiter = renamer?.folderPathDelimiter ?: FOLDER_DEFAULT_PATH_DELIMITER,
        )
    }

    /** Ends loading or changing: shows [stored] with [message], or for null that the folders could not be read. */
    private fun showFolders(stored: StoredFolders?, message: Message?) {
        updateState { state ->
            state.copy(
                isLoading = false,
                folders = stored?.folders ?: state.folders,
                renameableFolderServerIds = stored?.renameableServerIds.orEmpty(),
                deletableFolderServerIds = stored?.deletableServerIds.orEmpty(),
                folderPathDelimiter = stored?.folderPathDelimiter ?: state.folderPathDelimiter,
                isChanging = false,
                message = if (stored == null) Message.LoadFailed else message,
            )
        }
    }

    private class StoredFolders(
        val folders: List<RemoteFolder>,
        val renameableServerIds: Set<String>,
        val deletableServerIds: Set<String>,
        val folderPathDelimiter: FolderPathDelimiter,
    ) {
        val hasNoChangeableFolder: Boolean get() = renameableServerIds.isEmpty() && deletableServerIds.isEmpty()
    }
}

private fun RemoteFolderChangeOutcome.Error.toMessage(): Message = when (this) {
    RemoteFolderChangeOutcome.Error.NotFound -> Message.NotFound
    is RemoteFolderChangeOutcome.Error.Rejected -> Message.Rejected(reason)
    is RemoteFolderChangeOutcome.Error.Failed -> Message.Failed(reason)
}
