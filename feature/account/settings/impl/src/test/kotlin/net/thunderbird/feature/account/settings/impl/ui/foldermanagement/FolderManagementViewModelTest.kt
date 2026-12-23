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
import net.thunderbird.feature.mail.folder.api.data.FolderError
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
    fun `rename folder should show Done and the reloaded folders`() = runMviTest {
        val folder = remoteFolder()
        val renamedFolder = folder.copy(name = "Renamed")
        val repository = FakeRemoteFolderQueryRepository(listOf(folder))
        val renamer = FakeRemoteFolderRenamer(onRename = { repository.folders = listOf(renamedFolder) })
        val testSubject = createTestSubject(repository = repository, renamer = renamer)

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.RenameFolder(folder, "Renamed"))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(renamedFolder))
        assertThat(renamer.lastFolderServerId).isEqualTo(folder.serverId)
        assertThat(renamer.lastName).isEqualTo("Renamed")
    }

    @Test
    fun `rename nested folder should keep it under its parent`() = runMviTest {
        val parent = remoteFolder(name = "Work")
        val child = remoteFolder(name = "Work/Projects")
        val renamedChild = child.copy(name = "Work/Clients")
        val repository = FakeRemoteFolderQueryRepository(listOf(parent, child))
        val renamer = FakeRemoteFolderRenamer(onRename = { repository.folders = listOf(parent, renamedChild) })
        val testSubject = createTestSubject(repository = repository, renamer = renamer)

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.RenameFolder(child, "Clients"))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(parent, renamedChild))
    }

    @Test
    fun `rename parent folder should update the paths of its subfolders`() = runMviTest {
        val parent = remoteFolder(name = "Work")
        val child = remoteFolder(name = "Work/Projects")
        val renamedParent = parent.copy(name = "Office")
        val movedChild = child.copy(name = "Office/Projects")
        val repository = FakeRemoteFolderQueryRepository(listOf(parent, child))
        val renamer = FakeRemoteFolderRenamer(onRename = { repository.folders = listOf(renamedParent, movedChild) })
        val testSubject = createTestSubject(repository = repository, renamer = renamer)

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.RenameFolder(parent, "Office"))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(renamedParent, movedChild))
    }

    @Test
    fun `delete parent folder should show Done and remove its subfolders`() = runMviTest {
        val parent = remoteFolder(name = "Work")
        val child = remoteFolder(name = "Work/Projects")
        val other = remoteFolder(name = "Other")
        val repository = FakeRemoteFolderQueryRepository(listOf(parent, child, other))
        val deleter = FakeRemoteFolderDeleter(onDelete = { repository.folders = listOf(other) })
        val testSubject = createTestSubject(repository = repository, deleter = deleter)

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.DeleteFolder(parent))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(other))
        assertThat(deleter.lastFolderServerId).isEqualTo(parent.serverId)
    }

    @Test
    fun `failed reload after a change should show LoadFailed`() = runMviTest {
        val folder = remoteFolder()
        val repository = FakeRemoteFolderQueryRepository(listOf(folder))
        val deleter = FakeRemoteFolderDeleter(onDelete = { repository.isFailing = true })
        val testSubject = createTestSubject(repository = repository, deleter = deleter)

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.DeleteFolder(folder))
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem().message).isEqualTo(Message.LoadFailed)
    }

    @Test
    fun `Rejected rename outcome should be shown`() = runMviTest {
        val folder = remoteFolder()
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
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
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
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
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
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
        assertThat(testSubject.state.value.isUnsupported).isEqualTo(true)
    }

    @Test
    fun `account that supports only one action should not be unsupported`() = runMviTest {
        val testSubject = createTestSubject(
            renamer = FakeRemoteFolderRenamer(isRenameSupported = false),
        )

        advanceUntilIdle()

        assertThat(testSubject.state.value.canRename).isEqualTo(false)
        assertThat(testSubject.state.value.canDelete).isEqualTo(true)
        assertThat(testSubject.state.value.isUnsupported).isEqualTo(false)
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
        repository: RemoteFolderQueryRepository = FakeRemoteFolderQueryRepository(),
        renamer: FakeRemoteFolderRenamer = FakeRemoteFolderRenamer(),
        deleter: FakeRemoteFolderDeleter = FakeRemoteFolderDeleter(),
    ) = FolderManagementViewModel(
        accountId = accountId,
        remoteFolderQueryRepository = repository,
        remoteFolderRenamerFactory = RemoteFolderRenamer.Factory { renamer },
        remoteFolderDeleterFactory = RemoteFolderDeleter.Factory { deleter },
    )

    private fun doneState(vararg folders: RemoteFolder) = State(
        isLoading = false,
        folders = folders.toList(),
        canRename = true,
        canDelete = true,
        message = Message.Done,
    )

    private fun remoteFolder(name: String = "Folder") = RemoteFolder(
        id = FolderIdFactory.create(),
        serverId = "server-id-of-$name",
        name = name,
        type = FolderType.REGULAR,
    )
}

private class FakeRemoteFolderQueryRepository(
    var folders: List<RemoteFolder> = emptyList(),
) : RemoteFolderQueryRepository {
    var isFailing = false

    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> =
        if (isFailing) {
            Outcome.failure(FolderError.AccountNotFound(throwable = IllegalStateException()))
        } else {
            Outcome.success(folders)
        }
}

private class FakeRemoteFolderRenamer(
    override val isRenameSupported: Boolean = true,
    private val result: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.success(RemoteFolderChangeOutcome.Success.Done),
    private val onRename: () -> Unit = {},
) : RemoteFolderRenamer {
    var lastFolderServerId: String? = null
    var lastName: String? = null

    override suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        lastFolderServerId = folderServerId
        lastName = newName
        onRename()
        return result
    }
}

private class FakeRemoteFolderDeleter(
    override val isDeleteSupported: Boolean = true,
    private val result: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.success(RemoteFolderChangeOutcome.Success.Done),
    private val onDelete: () -> Unit = {},
) : RemoteFolderDeleter {
    var lastFolderServerId: String? = null

    override suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        lastFolderServerId = folderServerId
        onDelete()
        return result
    }
}
