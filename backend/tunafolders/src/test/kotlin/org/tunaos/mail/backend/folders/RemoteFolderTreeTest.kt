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
    fun `mirror stores the folder tree with paths and types`() {
        testSubject.mirror(FOLDERS)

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
    fun `changeability comes from provider nodes and unknown folders are not changeable`() {
        testSubject.mirror(FOLDERS)

        assertThat(testSubject.isChangeable(WORK)).isEqualTo(true)
        assertThat(testSubject.isChangeable(INBOX)).isEqualTo(false)
        assertThat(testSubject.isChangeable("unknown")).isEqualTo(false)
    }

    @Test
    fun `changeability is remembered by a new tree on the same storage`() {
        RemoteFolderTree(storage, provider).mirror(FOLDERS)

        assertThat(testSubject.isChangeable(WORK)).isEqualTo(true)
        assertThat(testSubject.isChangeable(INBOX)).isEqualTo(false)
    }

    @Test
    fun `no folder is changeable until a tree has been mirrored`() {
        val beforeMirror = testSubject.isChangeable(WORK)
        RemoteFolderTree(storage, provider).mirror(FOLDERS)
        val afterMirror = testSubject.isChangeable(WORK)

        assertThat(beforeMirror).isEqualTo(false)
        assertThat(afterMirror).isEqualTo(true)
    }

    @Test
    fun `mirrors at the same time create each folder once`() {
        val firstMirrorReadStore = CountDownLatch(1)
        val secondMirrorReadStore = CountDownLatch(1)
        val slowStorage = object : BackendStorage by storage {
            override fun getFolderServerIds(): List<String> = storage.getFolderServerIds().also {
                if (firstMirrorReadStore.count > 0) {
                    firstMirrorReadStore.countDown()
                    // Leaves the second mirror time to read the store too, which it must not do yet.
                    secondMirrorReadStore.await(200, TimeUnit.MILLISECONDS)
                } else {
                    secondMirrorReadStore.countDown()
                }
            }
        }
        val testSubject = RemoteFolderTree(slowStorage, provider)
        var failure: Throwable? = null

        val firstMirror = thread { runCatching { testSubject.mirror(FOLDERS) }.onFailure { failure = it } }
        firstMirrorReadStore.await()
        runCatching { testSubject.mirror(FOLDERS) }.onFailure { failure = it }
        firstMirror.join()

        assertThat(failure).isNull()
    }

    @Test
    fun `mirror renames changed folders and drops deleted ones`() {
        testSubject.mirror(FOLDERS)

        testSubject.mirror(listOf(folder(WORK, "Office"), folder("new", "New", parentId = WORK)))

        assertThat(storedPaths()).isEqualTo(mapOf(WORK to "Office", "new" to "Office/New"))
    }

    @Test
    fun `a parent loop ends before a folder is named twice`() {
        testSubject.mirror(
            listOf(
                folder("a", "A", parentId = "b"),
                folder("b", "B", parentId = "a"),
                folder("self", "Self", parentId = "self"),
                folder("below", "Below", parentId = "a"),
            ),
        )

        assertThat(storedPaths()).isEqualTo(
            mapOf("a" to "B/A", "b" to "A/B", "self" to "Self", "below" to "B/A/Below"),
        )
    }

    @Test
    fun `a folder whose parent is not in the tree is at the top`() {
        testSubject.mirror(listOf(folder("orphan", "Orphan", parentId = "gone")))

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
        testSubject.mirror(FOLDERS)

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
        testSubject.mirror(FOLDERS)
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
        testSubject.mirror(FOLDERS)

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
