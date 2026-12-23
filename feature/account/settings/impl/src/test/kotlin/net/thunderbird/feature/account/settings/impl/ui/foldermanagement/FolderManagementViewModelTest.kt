package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.lifecycle.viewModelScope
import app.k9mail.core.ui.compose.testing.mvi.MviContext
import app.k9mail.core.ui.compose.testing.mvi.MviTurbines
import app.k9mail.core.ui.compose.testing.mvi.advanceUntilIdle
import app.k9mail.core.ui.compose.testing.mvi.runMviTest
import app.k9mail.core.ui.compose.testing.mvi.turbinesWithInitialStateCheck
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.test.runCurrent
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderListRefreshError
import net.thunderbird.backend.api.folder.RemoteFolderListRefresher
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.logging.testing.TestLogger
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
        turbines.awaitWorkingState()
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(renamedFolder))
        assertThat(renamer.lastFolderServerId).isEqualTo(folder.serverId)
        assertThat(renamer.lastName).isEqualTo("Renamed")
    }

    @Test
    fun `state should carry the renamer's path delimiter`() = runMviTest {
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(remoteFolder(name = "Work.Projects"))),
            renamer = FakeRemoteFolderRenamer(folderPathDelimiter = "."),
        )

        advanceUntilIdle()

        assertThat(testSubject.state.value.folderPathDelimiter).isEqualTo(".")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `rename should show working and ignore a second rename while pending`() = runMviTest {
        val folder = remoteFolder()
        val repository = FakeRemoteFolderQueryRepository(listOf(folder))
        val requestStarted = CompletableDeferred<Unit>()
        val completeRequest = CompletableDeferred<Unit>()
        val renamer = FakeRemoteFolderRenamer(
            onRename = {
                requestStarted.complete(Unit)
                completeRequest.await()
                repository.folders = listOf(folder.copy(name = "Renamed"))
            },
        )
        val testSubject = createTestSubject(
            repository = repository,
            renamer = renamer,
        )

        val turbines = initializedTurbines(testSubject)
        val event = Event.RenameFolder(folder, "Renamed")
        testSubject.event(event)
        turbines.awaitWorkingState()
        testScope.runCurrent()
        testSubject.event(event)

        assertThat(requestStarted.isCompleted).isEqualTo(true)

        completeRequest.complete(Unit)
        advanceUntilIdle()

        assertThat(renamer.callCount).isEqualTo(1)
        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(folder.copy(name = "Renamed")))
        turbines.stateTurbine.ensureAllEventsConsumed()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `delete should ignore a second delete while pending`() = runMviTest {
        val folder = remoteFolder()
        val repository = FakeRemoteFolderQueryRepository(listOf(folder))
        val requestStarted = CompletableDeferred<Unit>()
        val completeRequest = CompletableDeferred<Unit>()
        val deleter = FakeRemoteFolderDeleter(
            onDelete = {
                requestStarted.complete(Unit)
                completeRequest.await()
                repository.folders = emptyList()
            },
        )
        val testSubject = createTestSubject(
            repository = repository,
            deleter = deleter,
        )

        val turbines = initializedTurbines(testSubject)
        val event = Event.DeleteFolder(folder)
        testSubject.event(event)
        turbines.awaitWorkingState()
        testScope.runCurrent()
        testSubject.event(event)

        assertThat(requestStarted.isCompleted).isEqualTo(true)

        completeRequest.complete(Unit)
        advanceUntilIdle()

        assertThat(deleter.callCount).isEqualTo(1)
        assertThat(turbines.awaitStateItem()).isEqualTo(doneState())
        turbines.stateTurbine.ensureAllEventsConsumed()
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
        turbines.awaitWorkingState()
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
        turbines.awaitWorkingState()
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
        turbines.awaitWorkingState()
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
        turbines.awaitWorkingState()
        advanceUntilIdle()

        val finalState = turbines.awaitStateItem()
        assertThat(finalState.message).isEqualTo(Message.LoadFailed)
        assertThat(finalState.isChanging).isEqualTo(false)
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
        turbines.awaitWorkingState()
        advanceUntilIdle()

        val finalState = turbines.awaitStateItem()
        assertThat(finalState.message).isEqualTo(Message.Rejected("Invalid name"))
        assertThat(finalState.isChanging).isEqualTo(false)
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
        turbines.awaitWorkingState()
        advanceUntilIdle()

        val finalState = turbines.awaitStateItem()
        assertThat(finalState.message).isEqualTo(Message.NotFound)
        assertThat(finalState.isChanging).isEqualTo(false)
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
        turbines.awaitWorkingState()
        advanceUntilIdle()

        val finalState = turbines.awaitStateItem()
        assertThat(finalState.message).isEqualTo(Message.Failed("Server unavailable"))
        assertThat(finalState.isChanging).isEqualTo(false)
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

    @Test
    fun `refresh should update the folders from the server and show them`() = runMviTest {
        val folder = remoteFolder("Work")
        val folderNewOnServer = remoteFolder("New")
        val repository = FakeRemoteFolderQueryRepository(listOf(folder))
        val refresher = FakeRemoteFolderListRefresher(onRefresh = { repository.folders = listOf(folderNewOnServer) })
        val testSubject = createTestSubject(repository = repository, refresher = refresher)

        val turbines = initializedTurbines(testSubject)
        assertThat(refresher.accountIds).isEmpty()
        testSubject.event(Event.Refresh)
        val loadingState = turbines.awaitStateItem()
        advanceUntilIdle()

        assertThat(loadingState.isLoading).isEqualTo(true)
        assertThat(turbines.awaitStateItem()).isEqualTo(doneState(folderNewOnServer).copy(message = null))
        assertThat(refresher.accountIds).containsExactly(ACCOUNT_ID)
    }

    @Test
    fun `failed refresh should be reported and keep the stored folders`() = runMviTest {
        val folder = remoteFolder("Work")
        val refresher = FakeRemoteFolderListRefresher(
            result = Outcome.failure(RemoteFolderListRefreshError("offline")),
        )
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
            refresher = refresher,
        )

        val turbines = initializedTurbines(testSubject)
        testSubject.event(Event.Refresh)
        turbines.awaitStateItem()
        advanceUntilIdle()

        assertThat(turbines.awaitStateItem())
            .isEqualTo(doneState(folder).copy(message = Message.RefreshFailed("offline")))
    }

    @Test
    fun `first load should ask the server when no stored folder is changeable`() = runMviTest {
        val folder = remoteFolder("Work")
        val changeableServerIds = mutableSetOf<String>()
        val refresher = FakeRemoteFolderListRefresher(onRefresh = { changeableServerIds += folder.serverId })

        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
            renamer = FakeRemoteFolderRenamer(changeableServerIds = changeableServerIds),
            deleter = FakeRemoteFolderDeleter(changeableServerIds = changeableServerIds),
            refresher = refresher,
        )
        advanceUntilIdle()

        assertThat(refresher.accountIds).containsExactly(ACCOUNT_ID)
        assertThat(testSubject.state.value).isEqualTo(doneState(folder).copy(message = null))
    }

    @Test
    fun `first load should not ask the server for an unsupported account`() = runMviTest {
        val refresher = FakeRemoteFolderListRefresher()

        createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(remoteFolder())),
            renamer = FakeRemoteFolderRenamer(isRenameSupported = false),
            deleter = FakeRemoteFolderDeleter(isDeleteSupported = false),
            refresher = refresher,
        )
        advanceUntilIdle()

        assertThat(refresher.accountIds).isEmpty()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `started rename should complete after the view model is cleared`() = runMviTest {
        val folder = remoteFolder()
        val completeRequest = CompletableDeferred<Unit>()
        var isMirrored = false
        val renamer = FakeRemoteFolderRenamer(
            onRename = {
                completeRequest.await()
                currentCoroutineContext().ensureActive()
                isMirrored = true
            },
        )
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
            renamer = renamer,
        )
        advanceUntilIdle()

        testSubject.event(Event.RenameFolder(folder, "Renamed"))
        testScope.runCurrent()
        testSubject.viewModelScope.cancel()
        testScope.runCurrent()
        completeRequest.complete(Unit)
        advanceUntilIdle()

        assertThat(renamer.callCount).isEqualTo(1)
        assertThat(isMirrored).isEqualTo(true)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `started delete should complete after the view model is cleared`() = runMviTest {
        val folder = remoteFolder()
        val completeRequest = CompletableDeferred<Unit>()
        var isMirrored = false
        val deleter = FakeRemoteFolderDeleter(
            onDelete = {
                completeRequest.await()
                currentCoroutineContext().ensureActive()
                isMirrored = true
            },
        )
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
            deleter = deleter,
        )
        advanceUntilIdle()

        testSubject.event(Event.DeleteFolder(folder))
        testScope.runCurrent()
        testSubject.viewModelScope.cancel()
        testScope.runCurrent()
        completeRequest.complete(Unit)
        advanceUntilIdle()

        assertThat(deleter.callCount).isEqualTo(1)
        assertThat(isMirrored).isEqualTo(true)
    }

    @Test
    fun `backends and changeability should be read on the IO dispatcher`() = runMviTest {
        val ioDispatcher = TrackingDispatcher(mainDispatcher.testDispatcher)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val record = { call: String -> calls += call to ioDispatcher.isRunning }
        val folder = remoteFolder()

        FolderManagementViewModel(
            accountId = ACCOUNT_ID,
            remoteFolderQueryRepository = FakeRemoteFolderQueryRepository(listOf(folder)),
            remoteFolderRenamerFactory = {
                record("create renamer")
                FakeRemoteFolderRenamer(onCanRename = { record("canRename") })
            },
            remoteFolderDeleterFactory = {
                record("create deleter")
                FakeRemoteFolderDeleter(onCanDelete = { record("canDelete") })
            },
            remoteFolderListRefresher = FakeRemoteFolderListRefresher(),
            logger = TestLogger(),
            ioDispatcher = ioDispatcher,
        )
        advanceUntilIdle()

        assertThat(calls).containsExactly(
            "create renamer" to true,
            "create deleter" to true,
            "canRename" to true,
            "canDelete" to true,
        )
    }

    @Test
    fun `account that cannot be resolved should show LoadFailed`() = runMviTest {
        val refresher = FakeRemoteFolderListRefresher()
        val failingRenamer = createTestSubject(
            refresher = refresher,
            renamerFactory = { error("Account not found") },
        )
        val failingDeleter = createTestSubject(
            refresher = refresher,
            deleterFactory = { error("Unsupported account type") },
        )

        advanceUntilIdle()

        val loadFailedState = State(isLoading = false, message = Message.LoadFailed)
        assertThat(failingRenamer.state.value).isEqualTo(loadFailedState)
        assertThat(failingDeleter.state.value).isEqualTo(loadFailedState)
        assertThat(refresher.accountIds).isEmpty()
    }

    @Test
    fun `refresh should resolve the backend again after that failed`() = runMviTest {
        val folder = remoteFolder()
        val refresher = FakeRemoteFolderListRefresher()
        var isResolvable = false
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
            refresher = refresher,
            renamerFactory = { if (isResolvable) FakeRemoteFolderRenamer() else error("Unavailable") },
        )
        advanceUntilIdle()

        testSubject.event(Event.Refresh)
        advanceUntilIdle()
        val stateWhileUnresolvable = testSubject.state.value
        isResolvable = true
        testSubject.event(Event.Refresh)
        advanceUntilIdle()

        assertThat(stateWhileUnresolvable).isEqualTo(State(isLoading = false, message = Message.LoadFailed))
        assertThat(testSubject.state.value).isEqualTo(doneState(folder).copy(message = null))
        assertThat(refresher.accountIds).containsExactly(ACCOUNT_ID)
    }

    @Test
    fun `failure to read changeability should show LoadFailed`() = runMviTest {
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(remoteFolder())),
            renamer = FakeRemoteFolderRenamer(onCanRename = { error("Store is gone") }),
        )

        advanceUntilIdle()

        assertThat(testSubject.state.value)
            .isEqualTo(State(isLoading = false, canRename = true, canDelete = true, message = Message.LoadFailed))
    }

    @Test
    fun `rename and delete that throw should be reported as failed`() = runMviTest {
        val folder = remoteFolder()
        val testSubject = createTestSubject(
            repository = FakeRemoteFolderQueryRepository(listOf(folder)),
            renamer = FakeRemoteFolderRenamer(onRename = { error("Account not found") }),
            deleter = FakeRemoteFolderDeleter(onDelete = { error("Store is gone") }),
        )
        advanceUntilIdle()

        testSubject.event(Event.RenameFolder(folder, "Renamed"))
        advanceUntilIdle()
        val stateAfterRename = testSubject.state.value
        testSubject.event(Event.DeleteFolder(folder))
        advanceUntilIdle()

        assertThat(stateAfterRename)
            .isEqualTo(doneState(folder).copy(message = Message.Failed("Account not found")))
        assertThat(testSubject.state.value)
            .isEqualTo(doneState(folder).copy(message = Message.Failed("Store is gone")))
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

    private suspend fun MviTurbines<State, FolderManagementContract.Effect>.awaitWorkingState() {
        val workingState = awaitStateItem()
        assertThat(workingState.isChanging).isEqualTo(true)
        assertThat(workingState.message).isEqualTo(Message.Working)
    }

    private fun createTestSubject(
        repository: RemoteFolderQueryRepository = FakeRemoteFolderQueryRepository(),
        renamer: FakeRemoteFolderRenamer = FakeRemoteFolderRenamer(),
        deleter: FakeRemoteFolderDeleter = FakeRemoteFolderDeleter(),
        refresher: RemoteFolderListRefresher = FakeRemoteFolderListRefresher(),
        renamerFactory: RemoteFolderRenamer.Factory = RemoteFolderRenamer.Factory { renamer },
        deleterFactory: RemoteFolderDeleter.Factory = RemoteFolderDeleter.Factory { deleter },
    ) = FolderManagementViewModel(
        accountId = ACCOUNT_ID,
        remoteFolderQueryRepository = repository,
        remoteFolderRenamerFactory = renamerFactory,
        remoteFolderDeleterFactory = deleterFactory,
        remoteFolderListRefresher = refresher,
        logger = TestLogger(),
        ioDispatcher = mainDispatcher.testDispatcher,
    )

    private fun doneState(vararg folders: RemoteFolder) = State(
        isLoading = false,
        folders = folders.toList(),
        canRename = true,
        canDelete = true,
        renameableFolderServerIds = folders.mapTo(mutableSetOf()) { it.serverId },
        deletableFolderServerIds = folders.mapTo(mutableSetOf()) { it.serverId },
        message = Message.Done,
    )

    private fun remoteFolder(name: String = "Folder") = RemoteFolder(
        id = FolderIdFactory.create(),
        serverId = "server-id-of-$name",
        name = name,
        type = FolderType.REGULAR,
    )

    private companion object {
        val ACCOUNT_ID = AccountIdFactory.create()
    }
}

/** Runs everything on [delegate] and knows whether something it dispatched is running. */
private class TrackingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    var isRunning = false
        private set

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        delegate.dispatch(
            context,
            Runnable {
                isRunning = true
                try {
                    block.run()
                } finally {
                    isRunning = false
                }
            },
        )
    }
}

private class FakeRemoteFolderListRefresher(
    private val result: Outcome<Unit, RemoteFolderListRefreshError> = Outcome.success(Unit),
    private val onRefresh: () -> Unit = {},
) : RemoteFolderListRefresher {
    val accountIds = mutableListOf<AccountId>()

    override suspend fun refresh(accountId: AccountId): Outcome<Unit, RemoteFolderListRefreshError> {
        accountIds += accountId
        onRefresh()
        return result
    }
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
    override val folderPathDelimiter: String = "/",
    private val result: Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> =
        Outcome.success(RemoteFolderChangeOutcome.Success.Done),
    private val changeableServerIds: Set<String>? = null,
    private val onCanRename: () -> Unit = {},
    private val onRename: suspend () -> Unit = {},
) : RemoteFolderRenamer {
    var lastFolderServerId: String? = null
    var lastName: String? = null
    var callCount = 0

    override fun canRename(folderServerId: String): Boolean {
        onCanRename()
        return isRenameSupported && (changeableServerIds == null || folderServerId in changeableServerIds)
    }

    override suspend fun rename(
        folderServerId: String,
        newName: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        callCount++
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
    private val changeableServerIds: Set<String>? = null,
    private val onCanDelete: () -> Unit = {},
    private val onDelete: suspend () -> Unit = {},
) : RemoteFolderDeleter {
    var lastFolderServerId: String? = null
    var callCount = 0

    override fun canDelete(folderServerId: String): Boolean {
        onCanDelete()
        return isDeleteSupported && (changeableServerIds == null || folderServerId in changeableServerIds)
    }

    override suspend fun delete(
        folderServerId: String,
    ): Outcome<RemoteFolderChangeOutcome.Success, RemoteFolderChangeOutcome.Error> {
        callCount++
        lastFolderServerId = folderServerId
        onDelete()
        return result
    }
}
