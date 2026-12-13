package com.fsck.k9.ui.managefolders

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.liveData
import androidx.lifecycle.viewModelScope
import com.fsck.k9.controller.MessagingController
import com.fsck.k9.helper.SingleLiveEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.fold
import net.thunderbird.core.android.account.LegacyAccount
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.api.Folder
import net.thunderbird.feature.mail.folder.api.FolderDetails
import net.thunderbird.feature.mail.folder.api.data.repository.FolderDetailsRepository
import net.thunderbird.legacy.logging.Log

private const val TAG = "FolderSettingsViewModel"

private const val NO_FOLDER_ID = 0L
private const val NOT_SUPPORTED = "not supported"

class FolderSettingsViewModel(
    private val accountManager: LegacyAccountManager,
    private val folderDetailsRepository: FolderDetailsRepository,
    private val messagingController: MessagingController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val actionLiveData = SingleLiveEvent<Action>()
    private var folderSettingsLiveData: LiveData<FolderSettingsResult>? = null

    private lateinit var accountId: AccountId
    private var folderId: Long = NO_FOLDER_ID

    val showClearFolderInMenu: Boolean
        get() = this::accountId.isInitialized && folderId != NO_FOLDER_ID

    val showRenameFolderInMenu: Boolean
        get() = canChangeRemoteFolder { it is RemoteFolderRenamer }

    val showDeleteFolderInMenu: Boolean
        get() = canChangeRemoteFolder { it is RemoteFolderDeleter }

    private var isLocalOnly = true

    private fun canChangeRemoteFolder(check: (Any) -> Boolean): Boolean {
        return showClearFolderInMenu && !isLocalOnly && check(messagingController.getBackend(accountId))
    }

    fun getFolderSettingsLiveData(accountId: AccountId, folderId: Long): LiveData<FolderSettingsResult> {
        return folderSettingsLiveData ?: createFolderSettingsLiveData(accountId, folderId).also {
            folderSettingsLiveData = it
        }
    }

    private fun createFolderSettingsLiveData(
        accountId: AccountId,
        folderId: Long,
    ): LiveData<FolderSettingsResult> {
        return liveData(context = viewModelScope.coroutineContext) {
            val folderDetails = folderDetailsRepository.loadFolderDetails(accountId, folderId)
            if (folderDetails == null) {
                Log.w(TAG, "Folder with ID $folderId not found")
                emit(FolderNotFound)
                return@liveData
            }

            this@FolderSettingsViewModel.accountId = accountId
            this@FolderSettingsViewModel.folderId = folderId
            isLocalOnly = folderDetails.folder.isLocalOnly

            val folderSettingsData = FolderSettingsData(
                folder = folderDetails.folder,
                dataStore = FolderSettingsDataStore(folderDetailsRepository, accountId, folderDetails),
            )
            emit(folderSettingsData)
        }
    }

    private suspend fun loadAccount(accountId: AccountId): LegacyAccount = withContext(ioDispatcher) {
        accountManager.findById(accountId) ?: error("Missing account: $accountId")
    }

    private suspend fun FolderDetailsRepository.loadFolderDetails(
        accountId: AccountId,
        folderId: Long,
    ): FolderDetails? = withContext(ioDispatcher) {
        findById(accountId, folderId).fold(onSuccess = { it }, onFailure = { null })
    }

    fun showClearFolderConfirmationDialog() {
        sendActionEvent(Action.ShowClearFolderConfirmationDialog)
    }

    fun onClearFolderConfirmation() {
        messagingController.clearFolder(accountId, folderId)
    }

    fun showRenameFolderDialog() {
        sendActionEvent(Action.ShowRenameFolderDialog)
    }

    fun showDeleteFolderConfirmationDialog() {
        sendActionEvent(Action.ShowDeleteFolderConfirmationDialog)
    }

    fun onRenameFolder(newName: String) {
        changeRemoteFolder { backend, folderServerId ->
            (backend as? RemoteFolderRenamer)?.rename(folderServerId, newName.trim())
        }
    }

    fun onDeleteFolderConfirmation() {
        changeRemoteFolder { backend, folderServerId ->
            (backend as? RemoteFolderDeleter)?.delete(folderServerId)
        }
    }

    private fun changeRemoteFolder(
        change: suspend (backend: Any, folderServerId: String) -> Outcome<
            RemoteFolderChangeOutcome.Success,
            RemoteFolderChangeOutcome.Error,
            >?,
    ) {
        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                val folderServerId = messagingController.getFolderServerId(accountId, folderId)
                change(messagingController.getBackend(accountId), folderServerId)
            }
            val failureReason = if (outcome == null) {
                NOT_SUPPORTED
            } else {
                outcome.fold(onSuccess = { null }, onFailure = { it.describe() })
            }
            if (failureReason == null) {
                withContext(ioDispatcher) { messagingController.refreshFolderListSynchronous(accountId) }
                sendActionEvent(Action.FolderChanged)
            } else {
                sendActionEvent(Action.ShowFolderChangeFailed(failureReason))
            }
        }
    }

    private fun RemoteFolderChangeOutcome.Error.describe(): String = when (this) {
        RemoteFolderChangeOutcome.Error.NotFound -> "folder not found"
        is RemoteFolderChangeOutcome.Error.Rejected -> reason
        is RemoteFolderChangeOutcome.Error.Failed -> reason
    }

    fun getActionEvents(): LiveData<Action> = actionLiveData

    private fun sendActionEvent(action: Action) {
        actionLiveData.value = action
    }
}

sealed class FolderSettingsResult
object FolderNotFound : FolderSettingsResult()
data class FolderSettingsData(val folder: Folder, val dataStore: FolderSettingsDataStore) : FolderSettingsResult()

sealed class Action {
    object ShowClearFolderConfirmationDialog : Action()
    object ShowRenameFolderDialog : Action()
    object ShowDeleteFolderConfirmationDialog : Action()
    object FolderChanged : Action()
    data class ShowFolderChangeFailed(val reason: String) : Action()
}
