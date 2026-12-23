package org.tunaos.mail.backend.folders

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import com.fsck.k9.mail.FolderType
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException

class RemoteFolderTreeTest {
    private val storage = InMemoryBackendStorage()
    private val provider = FakeRemoteFolderProvider(
        initialFolders = listOf(
            systemFolder(INBOX, "Inbox", FolderType.INBOX),
            systemFolder(DRAFTS, "Drafts", FolderType.DRAFTS),
            systemFolder(TRASH, "Trash", FolderType.TRASH),
            userFolder(WORK, "Work"),
            userFolder(PROJECTS, "Projects", parentId = WORK),
            labelNode(URGENT, "Urgent"),
        ),
    )
    private val logger = TestLogger()

    @Test
    fun `mirror updates the store with paths and folder types`() {
        RemoteFolderTree.mirror(storage, provider.folders)

        assertThat(storage.folders.mapValues { (_, folder) -> folder.name to folder.type }).isEqualTo(
            mapOf(
                INBOX to ("Inbox" to FolderType.INBOX),
                DRAFTS to ("Drafts" to FolderType.DRAFTS),
                TRASH to ("Trash" to FolderType.TRASH),
                WORK to ("Work" to FolderType.REGULAR),
                PROJECTS to ("Work/Projects" to FolderType.REGULAR),
                URGENT to ("Urgent" to FolderType.REGULAR),
            ),
        )
    }

    @Test
    fun `mirror renames changed folders and drops deleted ones`() {
        RemoteFolderTree.mirror(storage, provider.folders)
        provider.folders = provider.folders.filter { it.id != PROJECTS }.map {
            if (it.id == WORK) it.copy(label = "Office") else it
        }

        RemoteFolderTree.mirror(storage, provider.folders)

        assertThat(storage.folders.keys).containsOnly(INBOX, DRAFTS, TRASH, WORK, URGENT)
        assertThat(storage.getFolder(WORK).name).isEqualTo("Office")
    }

    @Test
    fun `create makes a folder under its parent and mirrors it`() = runTest {
        RemoteFolderTree.mirror(storage, provider.folders)
        var mirroredCount = 0

        val outcome = RemoteFolderTree.create(
            storage = storage,
            path = "Work/Clients",
            mustCreate = true,
            list = { provider.folders },
            create = provider::create,
            logger = logger,
            afterMirror = { mirroredCount++ },
        )

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.Created))
        val created = provider.folders.last()
        assertThat(created.parentId).isEqualTo(WORK)
        assertThat(created.label).isEqualTo("Clients")
        assertThat(storage.getFolder(created.id).name).isEqualTo("Work/Clients")
        assertThat(mirroredCount).isEqualTo(1)
    }

    @Test
    fun `create reports a folder that is already there`() = runTest {
        val initialSize = provider.folders.size
        var mirroredCount = 0

        val existing = RemoteFolderTree.create(
            storage = storage,
            path = "Work",
            mustCreate = false,
            list = { provider.folders },
            create = provider::create,
            afterMirror = { mirroredCount++ },
        )
        val required = RemoteFolderTree.create(
            storage = storage,
            path = "Work",
            mustCreate = true,
            list = { provider.folders },
            create = provider::create,
            afterMirror = { mirroredCount++ },
        )

        assertThat(existing).isEqualTo(Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists))
        assertThat(required).isEqualTo(Outcome.failure(RemoteFolderCreationOutcome.Error.AlreadyExists))
        assertThat(provider.folders.size).isEqualTo(initialSize)
        assertThat(mirroredCount).isEqualTo(0)
    }

    @Test
    fun `create fails without a parent folder, under a non-parent node, or when the server refuses`() = runTest {
        val initialSize = provider.folders.size

        val orphan = RemoteFolderTree.create(
            storage = storage,
            path = "Nowhere/Clients",
            mustCreate = true,
            list = { provider.folders },
            create = provider::create,
        )
        val underLabel = RemoteFolderTree.create(
            storage = storage,
            path = "Urgent/Clients",
            mustCreate = true,
            list = { provider.folders },
            create = provider::create,
        )
        provider.failure = MessagingException("folder_failed", true)
        val refused = RemoteFolderTree.create(
            storage = storage,
            path = "Clients",
            mustCreate = true,
            list = { provider.folders },
            create = provider::create,
            logger = logger,
        )

        assertThat(orphan).isInstanceOf<Outcome.Failure<RemoteFolderCreationOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderCreationOutcome.Error>::error)
            .isInstanceOf<RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder>()
        assertThat(underLabel).isInstanceOf<Outcome.Failure<RemoteFolderCreationOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderCreationOutcome.Error>::error)
            .isInstanceOf<RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder>()
        assertThat(refused).isInstanceOf<Outcome.Failure<RemoteFolderCreationOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderCreationOutcome.Error>::error)
            .isInstanceOf<RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder>()
        assertThat(provider.folders.size).isEqualTo(initialSize)
    }

    @Test
    fun `rename changes the folder name and the paths below it, keeping ids`() = runTest {
        RemoteFolderTree.mirror(storage, provider.folders)

        val outcome = RemoteFolderTree.rename(
            storage = storage,
            folderServerId = WORK,
            newName = "Office",
            list = { provider.folders },
            rename = provider::rename,
        )

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(storage.getFolder(WORK).name).isEqualTo("Office")
        assertThat(storage.getFolder(PROJECTS).name).isEqualTo("Office/Projects")
        assertThat(provider.folders.first { it.id == PROJECTS }.parentId).isEqualTo(WORK)
    }

    @Test
    fun `rename refuses a non-changeable folder, an unknown id, a blank name, and a path`() = runTest {
        RemoteFolderTree.mirror(storage, provider.folders)

        val system = RemoteFolderTree.rename(
            storage = storage,
            folderServerId = INBOX,
            newName = "Mail",
            list = { provider.folders },
            rename = provider::rename,
        )
        val unknown = RemoteFolderTree.rename(
            storage = storage,
            folderServerId = "nope",
            newName = "Mail",
            list = { provider.folders },
            rename = provider::rename,
        )
        val path = RemoteFolderTree.rename(
            storage = storage,
            folderServerId = WORK,
            newName = "A/B",
            list = { provider.folders },
            rename = provider::rename,
        )
        val blank = RemoteFolderTree.rename(
            storage = storage,
            folderServerId = WORK,
            newName = " ",
            list = { provider.folders },
            rename = provider::rename,
        )

        assertThat(system).isInstanceOf<Outcome.Failure<RemoteFolderChangeOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderChangeOutcome.Error>::error)
            .isInstanceOf<RemoteFolderChangeOutcome.Error.Rejected>()
        assertThat(unknown).isEqualTo(Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound))
        assertThat(path).isInstanceOf<Outcome.Failure<RemoteFolderChangeOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderChangeOutcome.Error>::error)
            .isInstanceOf<RemoteFolderChangeOutcome.Error.Rejected>()
        assertThat(blank).isInstanceOf<Outcome.Failure<RemoteFolderChangeOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderChangeOutcome.Error>::error)
            .isInstanceOf<RemoteFolderChangeOutcome.Error.Rejected>()
        assertThat(provider.folders.first { it.id == WORK }.label).isEqualTo("Work")
        assertThat(storage.getFolder(INBOX).name).isEqualTo("Inbox")
    }

    @Test
    fun `rename and delete report the server refusing`() = runTest {
        RemoteFolderTree.mirror(storage, provider.folders)
        val refusing: suspend (String, String) -> Unit = { _, _ ->
            throw MessagingException("folder_failed", true)
        }
        val refusingDelete: suspend (String) -> Unit = { _ ->
            throw MessagingException("folder_failed", true)
        }

        val renamed = RemoteFolderTree.rename(
            storage = storage,
            folderServerId = WORK,
            newName = "Office",
            list = { provider.folders },
            rename = refusing,
            logger = logger,
        )
        val deleted = RemoteFolderTree.delete(
            storage = storage,
            folderServerId = WORK,
            list = { provider.folders },
            delete = refusingDelete,
            logger = logger,
        )

        assertThat(renamed).isInstanceOf<Outcome.Failure<RemoteFolderChangeOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderChangeOutcome.Error>::error)
            .isInstanceOf<RemoteFolderChangeOutcome.Error.Failed>()
        assertThat(deleted).isInstanceOf<Outcome.Failure<RemoteFolderChangeOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderChangeOutcome.Error>::error)
            .isInstanceOf<RemoteFolderChangeOutcome.Error.Failed>()
        assertThat(storage.getFolder(WORK).name).isEqualTo("Work")
        assertThat(provider.folders.any { it.id == WORK }).isTrue()
    }

    @Test
    fun `delete removes the folder and the folders below it from the store`() = runTest {
        RemoteFolderTree.mirror(storage, provider.folders)

        val outcome = RemoteFolderTree.delete(
            storage = storage,
            folderServerId = WORK,
            list = { provider.folders },
            delete = provider::delete,
        )

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(provider.folders.map { it.id }).containsOnly(INBOX, DRAFTS, TRASH, URGENT)
        assertThat(storage.folders.keys).containsOnly(INBOX, DRAFTS, TRASH, URGENT)
    }

    @Test
    fun `delete refuses a non-changeable folder and an unknown id`() = runTest {
        RemoteFolderTree.mirror(storage, provider.folders)
        val initialSize = provider.folders.size

        val system = RemoteFolderTree.delete(
            storage = storage,
            folderServerId = TRASH,
            list = { provider.folders },
            delete = provider::delete,
        )
        val unknown = RemoteFolderTree.delete(
            storage = storage,
            folderServerId = "nope",
            list = { provider.folders },
            delete = provider::delete,
        )

        assertThat(system).isInstanceOf<Outcome.Failure<RemoteFolderChangeOutcome.Error>>()
            .prop(Outcome.Failure<RemoteFolderChangeOutcome.Error>::error)
            .isInstanceOf<RemoteFolderChangeOutcome.Error.Rejected>()
        assertThat(unknown).isEqualTo(Outcome.failure(RemoteFolderChangeOutcome.Error.NotFound))
        assertThat(provider.folders.size).isEqualTo(initialSize)
    }

    @Test
    fun `pathOf stops at a parent loop without repeating segments`() {
        val selfLoop = userFolder("self", "Self", parentId = "self")
        val loopA = userFolder("a", "Alpha", parentId = "b")
        val loopB = userFolder("b", "Beta", parentId = "a")
        val childOfLoop = userFolder("c", "Gamma", parentId = "b")
        val missingParent = userFolder("orphan", "Orphan", parentId = "missing")
        val byId = listOf(selfLoop, loopA, loopB, childOfLoop, missingParent).associateBy { it.id }

        assertThat(
            listOf(
                RemoteFolderTree.pathOf(selfLoop, byId),
                RemoteFolderTree.pathOf(loopB, byId),
                RemoteFolderTree.pathOf(childOfLoop, byId),
                RemoteFolderTree.pathOf(missingParent, byId),
            ),
        ).containsExactly(
            "Self",
            "Alpha/Beta",
            "Alpha/Beta/Gamma",
            "Orphan",
        )
    }

    private class FakeRemoteFolderProvider(initialFolders: List<RemoteFolderNode>) {
        var folders: List<RemoteFolderNode> = initialFolders
        var failure: MessagingException? = null

        fun create(name: String, parentId: String?) {
            failure?.let { throw it }
            val id = "folder-${folders.size + 1}"
            folders = folders + userFolder(id = id, label = name, parentId = parentId)
        }

        fun rename(id: String, name: String) {
            failure?.let { throw it }
            folders = folders.map { if (it.id == id) it.copy(label = name) else it }
        }

        fun delete(id: String) {
            failure?.let { throw it }
            val gone = mutableSetOf(id)
            do {
                val before = gone.size
                gone += folders.filter { it.parentId in gone }.map { it.id }
            } while (gone.size > before)
            folders = folders.filter { it.id !in gone }
        }
    }

    private companion object {
        const val INBOX = "inbox"
        const val DRAFTS = "drafts"
        const val TRASH = "trash"
        const val WORK = "work"
        const val PROJECTS = "projects"
        const val URGENT = "urgent"

        fun systemFolder(id: String, label: String, type: FolderType) = RemoteFolderNode(
            id = id,
            parentId = null,
            label = label,
            type = type,
            changeable = false,
            canHoldChildren = false,
        )

        fun userFolder(id: String, label: String, parentId: String? = null) = RemoteFolderNode(
            id = id,
            parentId = parentId,
            label = label,
            type = FolderType.REGULAR,
            changeable = true,
            canHoldChildren = true,
        )

        fun labelNode(id: String, label: String) = RemoteFolderNode(
            id = id,
            parentId = null,
            label = label,
            type = FolderType.REGULAR,
            changeable = true,
            canHoldChildren = false,
        )
    }
}
