package com.fsck.k9.ui.managefolders

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.fsck.k9.backend.api.Backend
import com.fsck.k9.controller.MessagingController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.mail.folder.FolderType
import net.thunderbird.feature.mail.folder.api.Folder
import net.thunderbird.feature.mail.folder.api.FolderDetails
import net.thunderbird.feature.mail.folder.api.data.repository.FolderDetailsRepository
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class FolderSettingsViewModelTest {
    private val accountId = AccountIdFactory.create()
    private val actions = mutableListOf<Action>()
    private val dispatcher = UnconfinedTestDispatcher()
    private val folderDetailsRepository = mock<FolderDetailsRepository>()
    private val messagingController = mock<MessagingController> {
        on { getFolderServerId(any(), any()) } doReturn SERVER_ID
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `rename and delete are offered for a backend that implements them`() = runTest {
        val viewModel = loadedViewModel(
            backendWithRenamerAndDeleter(Outcome.Success(RemoteFolderChangeOutcome.Success.Done)),
        )

        assertThat(viewModel.showRenameFolderInMenu).isTrue()
        assertThat(viewModel.showDeleteFolderInMenu).isTrue()
    }

    @Test
    fun `rename and delete are not offered for a backend that does not implement them`() = runTest {
        val viewModel = loadedViewModel(mock<Backend>())

        assertThat(viewModel.showRenameFolderInMenu).isFalse()
        assertThat(viewModel.showDeleteFolderInMenu).isFalse()
    }

    @Test
    fun `rename calls the backend with the trimmed name and refreshes the folder list`() = runTest {
        val backend = backendWithRenamerAndDeleter(Outcome.Success(RemoteFolderChangeOutcome.Success.Done))
        val viewModel = loadedViewModel(backend)

        viewModel.onRenameFolder("  New name ")

        verify(backend as RemoteFolderRenamer).rename(SERVER_ID, "New name")
        verify(messagingController).refreshFolderListSynchronous(accountId)
        assertThat(lastAction()).isEqualTo(Action.FolderChanged)
    }

    @Test
    fun `delete calls the backend and refreshes the folder list`() = runTest {
        val backend = backendWithRenamerAndDeleter(Outcome.Success(RemoteFolderChangeOutcome.Success.Done))
        val viewModel = loadedViewModel(backend)

        viewModel.onDeleteFolderConfirmation()

        verify(backend as RemoteFolderDeleter).delete(SERVER_ID)
        verify(messagingController).refreshFolderListSynchronous(accountId)
        assertThat(lastAction()).isEqualTo(Action.FolderChanged)
    }

    @Test
    fun `a rejected change is reported and the folder list is not refreshed`() = runTest {
        val backend = backendWithRenamerAndDeleter(
            Outcome.Failure(RemoteFolderChangeOutcome.Error.Rejected("system folder")),
        )
        val viewModel = loadedViewModel(backend)

        viewModel.onDeleteFolderConfirmation()

        verify(messagingController, never()).refreshFolderListSynchronous(any())
        assertThat(lastAction()).isEqualTo(Action.ShowFolderChangeFailed("system folder"))
    }

    private fun backendWithRenamerAndDeleter(
        outcome: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error>,
    ): Backend {
        val backend = mock<Backend>(extraInterfaces = arrayOf(RemoteFolderRenamer::class, RemoteFolderDeleter::class))
        kotlinx.coroutines.runBlocking {
            whenever((backend as RemoteFolderRenamer).rename(any(), any())).thenReturn(outcome)
            whenever((backend as RemoteFolderDeleter).delete(any())).thenReturn(outcome)
        }
        return backend
    }

    private suspend fun loadedViewModel(backend: Backend): FolderSettingsViewModel {
        val folder = Folder(id = FOLDER_ID, name = "Projects", type = FolderType.REGULAR, isLocalOnly = false)
        val details = FolderDetails(
            folder = folder,
            isInTopGroup = false,
            isSyncEnabled = true,
            isVisible = true,
            isNotificationsEnabled = false,
            isPushEnabled = false,
        )
        whenever(folderDetailsRepository.findById(accountId, FOLDER_ID)).thenReturn(Outcome.Success(details))
        whenever(messagingController.getBackend(accountId)).thenReturn(backend)

        val viewModel = FolderSettingsViewModel(
            accountManager = mock(),
            folderDetailsRepository = folderDetailsRepository,
            messagingController = messagingController,
            ioDispatcher = dispatcher,
        )
        viewModel.getActionEvents().observeForever { actions.add(it) }
        viewModel.getFolderSettingsLiveData(accountId, FOLDER_ID).observeForever { }
        return viewModel
    }

    private fun lastAction(): Action? = actions.lastOrNull()

    private companion object {
        const val FOLDER_ID = 7L
        const val SERVER_ID = "Projects"
    }
}
