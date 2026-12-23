package com.fsck.k9.backend.imap

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome.Error
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import org.junit.Test

class CommandRenameFolderTest {
    private val logger = TestLogger()
    private val backendStorage = InMemoryBackendStorage(logger)
    private val imapStore = FakeRenamingImapStore()

    @Test
    fun `rename should keep the parent and the local folder`() {
        imapStore.addFolders("Work", "Work.Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Work.Old")

        val outcome = testSubject.rename("Work.Old", "New")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(imapStore.renames).containsExactly("Work.Old" to "Work.New")
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Work", "Work.New")
        assertThat(backendStorage.getFolder("Work.New")).isSameInstanceAs(localFolder)
        assertThat(localFolder.name).isEqualTo("Work.New")
    }

    @Test
    fun `refresh after a rename should keep the local folder`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")

        testSubject.rename("Old", "New")
        refreshFolderList()

        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `rename should use server ids without the configured prefix`() {
        imapStore.combinedPrefix = "INBOX."
        imapStore.addFolders("INBOX.Old")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.rename("Old", "New")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(imapStore.renames).containsExactly("Old" to "New")
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "New")
    }

    @Test
    fun `rename should reject a folder whose id is ambiguous with the configured prefix`() {
        // Without the prefix this is "INBOX.Old", which commands would send as the name of another folder.
        imapStore.combinedPrefix = "INBOX."
        imapStore.addFolders("INBOX.INBOX.Old")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.rename("INBOX.Old", "New")

        assertRejected(outcome)
    }

    @Test
    fun `rename should reject a folder with subfolders`() {
        imapStore.addFolders("Work", "Work.Projects")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.rename("Work", "Office")

        assertRejected(outcome)
        assertThat(testSubject.canRename("Work")).isFalse()
        assertThat(testSubject.canRename("Work.Projects")).isTrue()
    }

    @Test
    fun `rename should reject the inbox, special folders and Gmail's own folders`() {
        imapStore.serverFolders += FolderListItem("Sent", "Sent", FolderType.SENT, ".")
        imapStore.addFolders("[Gmail]/Important", "[Google Mail]/Important")
        val testSubject = createTestSubjectAfterRefresh()

        for (serverId in listOf("INBOX", "Sent", "[Gmail]/Important", "[Google Mail]/Important")) {
            assertRejected(testSubject.rename(serverId, "New"))
            assertThat(testSubject.canRename(serverId)).isFalse()
        }
    }

    @Test
    fun `rename should reject names that are not a single folder name`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()

        for (name in listOf("", "  ", "a.b", "a\rb", "a\nb", "a\u0000b", "a\u007Fb")) {
            assertRejected(testSubject.rename("Old", name))
        }
    }

    @Test
    fun `rename should reject the name of an existing folder`() {
        imapStore.addFolders("Work.Old", "Work.Existing")
        val testSubject = createTestSubjectAfterRefresh()

        assertRejected(testSubject.rename("Work.Old", "Existing"))
    }

    @Test
    fun `rename should reject the name of the inbox in any case`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()

        assertRejected(testSubject.rename("Old", "Inbox"))
    }

    @Test
    fun `rename of a folder missing on the server should return NotFound`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.serverFolders.removeAll { it.serverId == "Old" }

        val outcome = testSubject.rename("Old", "New")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.NotFound))
    }

    @Test
    fun `rename refused by the server should fail and leave the local store unchanged`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onRename = { false }

        val outcome = testSubject.rename("Old", "New")

        assertFailed(outcome)
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Old")
        assertThat(testSubject.canRename("Old")).isTrue()
    }

    @Test
    fun `rename that throws MessagingException should fail and leave the local store unchanged`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onRename = { throw MessagingException("offline") }

        val outcome = testSubject.rename("Old", "New")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("offline")))
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Old")
    }

    @Test
    fun `rename should replace a local folder that no longer exists on the server`() {
        imapStore.addFolders("Old", "New")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.serverFolders.removeAll { it.serverId == "New" }

        val outcome = testSubject.rename("Old", "New")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "New")
        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `renamed folder should be renameable again`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()

        testSubject.rename("Old", "New")

        assertThat(testSubject.canRename("Old")).isFalse()
        assertThat(testSubject.canRename("New")).isTrue()
    }

    @Test
    fun `rename on a server without hierarchy should treat the id as one name`() {
        imapStore.delimiter = null
        imapStore.addFolders("a/b")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.rename("a/b", "c/d")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(imapStore.renames).containsExactly("a/b" to "c/d")
        assertThat(testSubject.folderPathDelimiter).isEmpty()
    }

    @Test
    fun `canRename and delimiter should survive recreating the command on the same storage`() {
        imapStore.addFolders("Work", "Work.Projects")
        createTestSubjectAfterRefresh()
        val offlineStore = FakeRenamingImapStore().apply { isOffline = true }

        val testSubject = CommandRenameFolder(backendStorage, offlineStore, logger)

        assertThat(testSubject.canRename("Work.Projects")).isTrue()
        assertThat(testSubject.canRename("Work")).isFalse()
        assertThat(testSubject.folderPathDelimiter).isEqualTo(".")
    }

    @Test
    fun `canRename before the first refresh should return false`() {
        val testSubject = CommandRenameFolder(backendStorage, imapStore, logger)

        assertThat(testSubject.canRename("Work")).isFalse()
        assertThat(testSubject.folderPathDelimiter).isEqualTo("/")
    }

    @Test
    fun `rename should not log folder names`() {
        imapStore.addFolders("OldSecret")
        val testSubject = createTestSubjectAfterRefresh()
        logger.events.clear()

        testSubject.rename("OldSecret", "NewSecret")
        imapStore.onRename = { false }
        testSubject.rename("NewSecret", "OtherSecret")

        assertThat(logger.events.filter { "Secret" in it.message }).isEmpty()
    }

    private fun createTestSubjectAfterRefresh(): CommandRenameFolder {
        refreshFolderList()
        return CommandRenameFolder(backendStorage, imapStore, logger)
    }

    private fun refreshFolderList() {
        CommandRefreshFolderList(backendStorage, imapStore, logger).refreshFolderList()
    }

    private fun assertRejected(outcome: Outcome<RemoteFolderChangeOutcome.Success, Error>) {
        assertThat(outcome).isInstanceOf<Outcome.Failure<Error>>()
        assertThat((outcome as Outcome.Failure).error).isInstanceOf<Error.Rejected>()
        assertThat(imapStore.renames).isEmpty()
    }

    private fun assertFailed(outcome: Outcome<RemoteFolderChangeOutcome.Success, Error>) {
        assertThat(outcome).isInstanceOf<Outcome.Failure<Error>>()
        assertThat((outcome as Outcome.Failure).error).isInstanceOf<Error.Failed>()
    }

    private companion object {
        val DONE = Outcome.success(RemoteFolderChangeOutcome.Success.Done)
    }
}
