package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import app.k9mail.core.ui.compose.testing.mvi.MviContext
import app.k9mail.core.ui.compose.testing.mvi.MviTurbines
import app.k9mail.core.ui.compose.testing.mvi.advanceUntilIdle
import app.k9mail.core.ui.compose.testing.mvi.runMviTest
import app.k9mail.core.ui.compose.testing.mvi.turbinesWithInitialStateCheck
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.ui.testing.coroutines.MainDispatcherHelper
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Event
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Message
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.State
import net.thunderbird.feature.mail.folder.FolderIdFactory
import net.thunderbird.feature.mail.folder.FolderType
import net.thunderbird.feature.mail.folder.api.RemoteFolder
import net.thunderbird.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

class FolderManagementViewModelTest {

    private val mainDispatcher = MainDispatcherHelper()

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `rename folder should show Done and update the folder name`() = runMviTest {
        val folder = remoteFolder()
        val renamer = FakeRemoteFolderRenamer()
        val testSubject = createTestSubject(
            folders = listOf(folder),
            renamer = renamer,
        )

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.RenameFolder(folder, "Renamed"))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(
                isLoading = false,
                folders = listOf(folder.copy(name = "Renamed")),
                canRename = true,
                canDelete = true,
                message = Message.Done,
            ),
        )
        assertThat(renamer.lastFolderServerId).isEqualTo(folder.serverId)
        assertThat(renamer.lastName).isEqualTo("Renamed")
    }

    @Test
    fun `delete folder should show Done and remove the folder`() = runMviTest {
        val folder = remoteFolder()
        val deleter = FakeRemoteFolderDeleter()
        val testSubject = createTestSubject(
            folders = listOf(folder),
            deleter = deleter,
        )

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.DeleteFolder(folder))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(
                isLoading = false,
                folders = emptyList(),
                canRename = true,
                canDelete = true,
                message = Message.Done,
            ),
        )
        assertThat(deleter.lastFolderServerId).isEqualTo(folder.serverId)
    }

    @Test
    fun `Rejected rename outcome should be shown`() = runMviTest {
        val folder = remoteFolder()
        val testSubject = createTestSubject(
            folders = listOf(folder),
            renamer = FakeRemoteFolderRenamer(
                result = Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected("Invalid name")),
            ),
        )

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.RenameFolder(folder, "Invalid/name"))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem().message).isEqualTo(Message.Rejected("Invalid name"))
    }

    @Test
    fun `NotFound rename outcome should be shown`() = runMviTest {
        val folder = remoteFolder()
        val testSubject = createTestSubject(
            folders = listOf(folder),
            renamer = FakeRemoteFolderRenamer(
                result = Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound),
            ),
        )

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.RenameFolder(folder, "Renamed"))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem().message).isEqualTo(Message.NotFound)
    }

    @Test
    fun `Failed delete outcome should be shown`() = runMviTest {
        val folder = remoteFolder()
        val testSubject = createTestSubject(
            folders = listOf(folder),
            deleter = FakeRemoteFolderDeleter(
                result = Outcome.failure(RemoteFolderChangeOutcome.Error.Failed("Server unavailable")),
            ),
        )

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.DeleteFolder(folder))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem().message).isEqualTo(Message.Failed("Server unavailable"))
    }

    @Test
    fun `unsupported account should hide rename and delete actions`() = runMviTest {
        val testSubject = createTestSubject(
            renamer = FakeRemoteFolderRenamer(isRenameSupported = false),
            deleter = FakeRemoteFolderDeleter(isDeleteSupported = false),
        )

        advanceUntilIdle()

        assertThat(testSubject.state.value.canRename).isEqualTo(false)
        assertThat(testSubject.state.value.canDelete).isEqualTo(false)
    }

    private suspend fun MviContext.initializedTurbines(
        testSubject: FolderManagementViewModel,
    ): MviTurbines<State, FolderManagementContract.Effect> {
        advanceUntilIdle()
        return turbinesWithInitialStateCheck(
            viewModel = testSubject,
            initialState = testSubject.state.value,
        )
    }

    private fun createTestSubject(
        accountId: AccountId = AccountIdFactory.create(),
        folders: List<RemoteFolder> = emptyList(),
        renamer: FakeRemoteFolderRenamer = FakeRemoteFolderRenamer(),
        deleter: FakeRemoteFolderDeleter = FakeRemoteFolderDeleter(),
    ) = FolderManagementViewModel(
        accountId = accountId,
        remoteFolderQueryRepository = FakeRemoteFolderQueryRepository(folders),
        remoteFolderRenamerFactory = RemoteFolderRenamer.Factory { renamer },
        remoteFolderDeleterFactory = RemoteFolderDeleter.Factory { deleter },
    )

    private fun remoteFolder() = RemoteFolder(
        id = FolderIdFactory.create(),
        serverId = "server-folder-id",
        name = "Folder",
        type = FolderType.REGULAR,
    )
}

private class FakeRemoteFolderQueryRepository(
    private val folders: List<RemoteFolder>,
) : RemoteFolderQueryRepository {
    override suspend fun getAllByAccountId(accountId: AccountId) = Outcome.success(folders)
}

private class FakeRemoteFolderRenamer(
    override val isRenameSupported: Boolean = true,
    private val result: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.success(RemoteFolderChangeOutcome.Success.Done),
) : RemoteFolderRenamer {
    var lastFolderServerId: String? = null
    var lastName: String? = null

    override suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        lastFolderServerId = folderServerId
        lastName = newName
        return result
    }
}

private class FakeRemoteFolderDeleter(
    override val isDeleteSupported: Boolean = true,
    private val result: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.success(RemoteFolderChangeOutcome.Success.Done),
) : RemoteFolderDeleter {
    var lastFolderServerId: String? = null

    override suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        lastFolderServerId = folderServerId
        return result
    }
}
