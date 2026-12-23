package org.tunaos.mail.backend.folders

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.mail.FolderType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException

class RemoteFolderTreeTest {
    private val provider = FakeFolderProvider(FOLDERS)
    private val storage = InMemoryBackendStorage(TestLogger())
    private val testSubject = RemoteFolderTree(storage, provider)

    @Test
    fun `refresh stores the folder tree with paths and types`() = runTest {
        testSubject.refresh()

        assertThat(storage.folders.mapValues { (_, folder) -> folder.name to folder.type }).isEqualTo(
            mapOf(
                INBOX to ("Inbox" to FolderType.INBOX),
                WORK to ("Work" to FolderType.REGULAR),
                PROJECTS to ("Work/Projects" to FolderType.REGULAR),
                TAG to ("Tag" to FolderType.REGULAR),
            ),
        )
        assertThat(provider.mirrored).containsExactly(FOLDERS)
    }

    @Test
    fun `changeability comes from provider nodes and unknown folders are not changeable`() = runTest {
        testSubject.refresh()

        assertThat(testSubject.isChangeable(WORK)).isEqualTo(true)
        assertThat(testSubject.isChangeable(INBOX)).isEqualTo(false)
        assertThat(testSubject.isChangeable("unknown")).isEqualTo(false)
    }

    @Test
    fun `changeability is remembered by a new tree on the same storage`() = runTest {
        RemoteFolderTree(storage, provider).refresh()

        assertThat(testSubject.isChangeable(WORK)).isEqualTo(true)
        assertThat(testSubject.isChangeable(INBOX)).isEqualTo(false)
    }

    @Test
    fun `no folder is changeable until the tree has been refreshed`() = runTest {
        val beforeRefresh = testSubject.isChangeable(WORK)
        RemoteFolderTree(storage, provider).refresh()
        val afterRefresh = testSubject.isChangeable(WORK)

        assertThat(beforeRefresh).isEqualTo(false)
        assertThat(afterRefresh).isEqualTo(true)
    }

    @Test
    fun `refreshes at the same time create each folder once`() {
        val firstRefreshReadStore = CountDownLatch(1)
        val secondRefreshReadStore = CountDownLatch(1)
        val slowStorage = object : BackendStorage by storage {
            override fun getFolderServerIds(): List<String> = storage.getFolderServerIds().also {
                if (firstRefreshReadStore.count > 0) {
                    firstRefreshReadStore.countDown()
                    // Leaves the second refresh time to read the store too, which it must not do yet.
                    secondRefreshReadStore.await(200, TimeUnit.MILLISECONDS)
                } else {
                    secondRefreshReadStore.countDown()
                }
            }
        }
        val testSubject = RemoteFolderTree(slowStorage, provider)
        var failure: Throwable? = null
        fun refresh() {
            runCatching { runBlocking { testSubject.refresh() } }.onFailure { failure = it }
        }

        val firstRefresh = thread { refresh() }
        firstRefreshReadStore.await()
        refresh()
        firstRefresh.join()

        assertThat(failure).isNull()
    }

    @Test
    fun `a refresh that read the tree before a rename does not bring the old name back`() = runTest {
        val outcome = changeDuringRefresh { testSubject.rename(WORK, "Office") }

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(storedPaths()).isEqualTo(
            mapOf(INBOX to "Inbox", WORK to "Office", PROJECTS to "Office/Projects", TAG to "Tag"),
        )
    }

    @Test
    fun `a refresh that read the tree before a delete does not bring the folder back`() = runTest {
        val outcome = changeDuringRefresh { testSubject.delete(WORK) }

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(storage.folders.keys).containsOnly(INBOX, TAG)
    }

    @Test
    fun `a refresh that read the tree before a create does not drop the new folder`() = runTest {
        val outcome = changeDuringRefresh { testSubject.create("Clients", mustCreate = true) }

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.Created))
        assertThat(storage.folders.keys).containsOnly(INBOX, WORK, PROJECTS, TAG, "created")
    }

    /** Starts [change] while a refresh has read the provider's tree but not stored it yet, and finishes both. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> TestScope.changeDuringRefresh(change: suspend () -> T): T {
        testSubject.refresh()
        val finishRefresh = CompletableDeferred<Unit>()
        provider.onListed = {
            provider.onListed = {}
            finishRefresh.await()
        }
        val refresh = launch { testSubject.refresh() }
        runCurrent()

        val outcome = async { change() }
        runCurrent()
        finishRefresh.complete(Unit)
        refresh.join()

        return outcome.await()
    }

    @Test
    fun `changeability read during a refresh does not outlive it`() {
        storage.setExtraString("changeableFolderIds", "old")
        val staleIdsRead = CountDownLatch(1)
        val refreshed = CountDownLatch(1)
        val slowStorage = object : BackendStorage by storage {
            override fun getExtraString(name: String): String? = storage.getExtraString(name).also {
                staleIdsRead.countDown()
                // Leaves the refresh time to store the new ids, which it must not do yet.
                refreshed.await(200, TimeUnit.MILLISECONDS)
            }
        }
        val testSubject = RemoteFolderTree(slowStorage, provider)

        val reader = thread { testSubject.isChangeable(WORK) }
        staleIdsRead.await()
        runBlocking { testSubject.refresh() }
        refreshed.countDown()
        reader.join()

        assertThat(testSubject.isChangeable(WORK)).isEqualTo(true)
        assertThat(testSubject.isChangeable("old")).isEqualTo(false)
    }

    @Test
    fun `refresh renames changed folders and drops deleted ones`() = runTest {
        testSubject.refresh()

        provider.folders = listOf(folder(WORK, "Office"), folder("new", "New", parentId = WORK))
        testSubject.refresh()

        assertThat(storedPaths()).isEqualTo(mapOf(WORK to "Office", "new" to "Office/New"))
    }

    @Test
    fun `a parent loop ends before a folder is named twice`() = runTest {
        provider.folders = listOf(
            folder("a", "A", parentId = "b"),
            folder("b", "B", parentId = "a"),
            folder("self", "Self", parentId = "self"),
            folder("below", "Below", parentId = "a"),
        )

        testSubject.refresh()

        assertThat(storedPaths()).isEqualTo(
            mapOf("a" to "B/A", "b" to "A/B", "self" to "Self", "below" to "B/A/Below"),
        )
    }

    @Test
    fun `a folder whose parent is not in the tree is at the top`() = runTest {
        provider.folders = listOf(folder("orphan", "Orphan", parentId = "gone"))

        testSubject.refresh()

        assertThat(storedPaths()).isEqualTo(mapOf("orphan" to "Orphan"))
    }

    @Test
    fun `create makes the folder under its parent and mirrors it`() = runTest {
        val outcome = testSubject.create("Work/Clients", mustCreate = true)

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.Created))
        assertThat(provider.folders.last()).isEqualTo(folder("created", "Clients", parentId = WORK))
        assertThat(storage.getFolder("created").name).isEqualTo("Work/Clients")
    }

    @Test
    fun `create makes a folder at the top`() = runTest {
        val outcome = testSubject.create("Clients", mustCreate = true)

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.Created))
        assertThat(provider.folders.last()).isEqualTo(folder("created", "Clients"))
    }

    @Test
    fun `create reports a folder that is already there, by path or id`() = runTest {
        val existing = testSubject.create("Work/Projects", mustCreate = false)
        val existingId = testSubject.create(PROJECTS, mustCreate = false)
        val required = testSubject.create("Work/Projects", mustCreate = true)

        assertThat(existing).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists))
        assertThat(existingId).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists))
        assertThat(required).isEqualTo(Outcome.failure(RemoteFolderCreationOutcome.Error.AlreadyExists))
        assertThat(provider.folders).isEqualTo(FOLDERS)
    }

    @Test
    fun `create fails without a name or a parent that can hold it`() = runTest {
        val orphan = testSubject.create("Nowhere/Clients", mustCreate = true)
        val underTag = testSubject.create("Tag/Clients", mustCreate = true)
        val blank = testSubject.create("Work/ ", mustCreate = true)

        assertThat(orphan).isEqualTo(creationFailure("Fake has no folder Nowhere for Clients"))
        assertThat(underTag).isEqualTo(creationFailure("Fake has no folder Tag for Clients"))
        assertThat(blank).isEqualTo(creationFailure("Fake has no folder Work for  "))
        assertThat(provider.folders).isEqualTo(FOLDERS)
    }

    @Test
    fun `create reports the provider refusing`() = runTest {
        val refusal = MessagingException("refused")
        provider.failure = refusal

        val outcome = testSubject.create("Clients", mustCreate = true)

        assertThat(outcome).isEqualTo(creationFailure("refused"))
        assertThat(provider.failedChanges).containsExactly("create" to refusal)
        assertThat(storage.folders.keys).isEmpty()
    }

    @Test
    fun `rename changes the folder name and the paths below it, keeping ids`() = runTest {
        testSubject.refresh()

        val outcome = testSubject.rename(WORK, "Office")

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(storedPaths()).isEqualTo(
            mapOf(INBOX to "Inbox", WORK to "Office", PROJECTS to "Office/Projects", TAG to "Tag"),
        )
    }

    @Test
    fun `rename refuses a system folder, an unknown id, and a name that is a path or blank`() = runTest {
        val system = testSubject.rename(INBOX, "Mail")
        val unknown = testSubject.rename("nope", "Mail")
        val path = testSubject.rename(WORK, "A/B")
        val blank = testSubject.rename(WORK, " ")

        assertThat(system).isEqualTo(rejection("A system folder stays as it is"))
        assertThat(unknown).isEqualTo(Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound))
        assertThat(path).isEqualTo(rejection("Not a folder name: A/B"))
        assertThat(blank).isEqualTo(rejection("Not a folder name:  "))
        assertThat(provider.folders).isEqualTo(FOLDERS)
    }

    @Test
    fun `rename and delete report the provider refusing`() = runTest {
        testSubject.refresh()
        val refusal = MessagingException("refused")
        provider.failure = refusal

        val renamed = testSubject.rename(WORK, "Office")
        val deleted = testSubject.delete(WORK)

        assertThat(renamed).isEqualTo(Outcome.failure(RemoteFolderChangeOutcome.Error.Failed("refused")))
        assertThat(deleted).isEqualTo(Outcome.failure(RemoteFolderChangeOutcome.Error.Failed("refused")))
        assertThat(provider.failedChanges).containsExactly("rename" to refusal, "delete" to refusal)
        assertThat(storage.getFolder(WORK).name).isEqualTo("Work")
    }

    @Test
    fun `delete removes the folder and the folders below it from the store`() = runTest {
        testSubject.refresh()

        val outcome = testSubject.delete(WORK)

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(storage.folders.keys).containsOnly(INBOX, TAG)
    }

    @Test
    fun `delete refuses a system folder and an unknown id`() = runTest {
        val system = testSubject.delete(INBOX)
        val unknown = testSubject.delete("nope")

        assertThat(system).isEqualTo(rejection("A system folder stays as it is"))
        assertThat(unknown).isEqualTo(Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound))
        assertThat(provider.folders).isEqualTo(FOLDERS)
    }

    private fun storedPaths() = storage.folders.mapValues { (_, folder) -> folder.name }

    private fun creationFailure(reason: String) =
        Outcome.failure(RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder(reason))

    private fun rejection(reason: String) = Outcome.failure(RemoteFolderChangeOutcome.Error.Rejected(reason))

    private companion object {
        const val INBOX = "inbox"
        const val WORK = "work"
        const val PROJECTS = "projects"
        const val TAG = "tag"

        val FOLDERS = listOf(
            folder(INBOX, "Inbox").copy(type = FolderType.INBOX, isChangeable = false),
            folder(WORK, "Work"),
            folder(PROJECTS, "Projects", parentId = WORK),
            folder(TAG, "Tag").copy(canHoldChildren = false),
        )
    }
}

internal fun folder(id: String, label: String, parentId: String? = null) = RemoteFolderNode(
    id = id,
    parentId = parentId,
    label = label,
    type = FolderType.REGULAR,
    isChangeable = true,
    canHoldChildren = true,
)
