package com.fsck.k9.backend.imap

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome.Error
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import org.junit.Test

class CommandDeleteFolderTest {
    private val logger = TestLogger()
    private val backendStorage = InMemoryBackendStorage(logger)
    private val imapStore = FakeRenamingImapStore()

    @Test
    fun `delete should remove an empty folder on the server and locally and unsubscribe it`() {
        imapStore.addFolders("Work", "Work.Old")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.delete("Work.Old")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(imapStore.deleteCommands).containsExactly("Work.Old")
        assertThat(imapStore.serverFolders.map { it.serverId }).containsExactly("INBOX", "Work")
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Work")
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Work")
        assertThat(testSubject.canDelete("Work.Old")).isFalse()
    }

    @Test
    fun `delete of the last subfolder should make its parent deletable`() {
        imapStore.addFolders("Work", "Work.Old")
        val testSubject = createTestSubjectAfterRefresh()
        val canDeleteParentBefore = testSubject.canDelete("Work")

        testSubject.delete("Work.Old")

        assertThat(canDeleteParentBefore).isFalse()
        assertThat(testSubject.canDelete("Work")).isTrue()
    }

    @Test
    fun `delete should use server ids without the configured prefix`() {
        imapStore.combinedPrefix = "INBOX."
        imapStore.addFolders("INBOX.Old")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(imapStore.deleteCommands).containsExactly("Old")
        assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
    }

    @Test
    fun `delete should reject a folder with messages on the server even if the local copy is empty`() {
        imapStore.addFolders("Old")
        imapStore.messageCounts["Old"] = 1
        val testSubject = createTestSubjectAfterRefresh()
        val localMessageServerIds = backendStorage.getFolder("Old").getMessageServerIds()

        val outcome = testSubject.delete("Old")

        assertThat(localMessageServerIds).isEmpty()
        assertThat(outcome).isEqualTo(
            Outcome.failure(Error.Rejected("The folder still contains messages. Move or delete them first")),
        )
        assertNothingDeleted("Old")
    }

    @Test
    fun `delete should not be sent if the number of messages is unknown`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.beforeReadingMessageCount = { throw MessagingException("unknown") }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("unknown")))
        assertNothingDeleted("Old")
    }

    @Test
    fun `delete should reject a folder with subfolders, also hidden ones`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Work", "Work.Projects", "Private", "Private.Unsubscribed", "Office")
        imapStore.subscriptions -= "Private.Unsubscribed"
        imapStore.nonSelectableNames += "Office.NonSelectable"
        val testSubject = createTestSubjectAfterRefresh()

        for (serverId in listOf("Work", "Private", "Office")) {
            assertRejected(testSubject.delete(serverId))
            assertThat(testSubject.canDelete(serverId)).isFalse()
        }
    }

    @Test
    fun `delete should reject the inbox, special folders and Gmail's own folders`() {
        imapStore.serverFolders += FolderListItem("Sent", "Sent", FolderType.SENT, ".")
        imapStore.addFolders("[Gmail]/Important", "[Google Mail]/Important")
        val testSubject = createTestSubjectAfterRefresh()

        for (serverId in listOf("INBOX", "Sent", "[Gmail]/Important", "[Google Mail]/Important")) {
            assertRejected(testSubject.delete(serverId))
            assertThat(testSubject.canDelete(serverId)).isFalse()
        }
    }

    @Test
    fun `delete should reject a folder whose id is ambiguous with the configured prefix`() {
        imapStore.combinedPrefix = "INBOX."
        imapStore.addFolders("INBOX.INBOX.Old")
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.delete("INBOX.Old")

        assertRejected(outcome)
    }

    @Test
    fun `delete of a folder missing on the server should return NotFound`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.serverFolders.removeAll { it.serverId == "Old" }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.NotFound))
        assertThat(imapStore.deleteCommands).isEmpty()
    }

    @Test
    fun `delete of a hidden folder that is not stored locally should succeed`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Hidden")
        imapStore.subscriptions -= "Hidden"
        val testSubject = createTestSubjectAfterRefresh()

        val outcome = testSubject.delete("Hidden")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
    }

    @Test
    fun `delete refused by the server should fail and keep the local folder`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onDelete = { false }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("The server refused to delete the folder")))
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Old")
        assertThat(imapStore.subscriptions).contains("Old")
        assertThat(testSubject.canDelete("Old")).isTrue()
    }

    @Test
    fun `delete whose answer was lost should succeed if the folder is gone`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.afterDelete = { throw MessagingException("connection lost") }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
    }

    @Test
    fun `delete whose answer was lost should fail and keep the local folder if the folder is still there`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onDelete = { throw MessagingException("connection lost") }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("connection lost")))
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Old")
        assertThat(imapStore.subscriptions).contains("Old")
    }

    @Test
    fun `delete whose answer was lost should fail and keep the local folder if the folder list can't be read`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.afterDelete = {
            imapStore.beforeReadingFolders = { throw MessagingException("still offline") }
            throw MessagingException("connection lost")
        }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("connection lost")))
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Old")
    }

    @Test
    fun `delete should succeed even if the folder list can't be read afterwards`() {
        imapStore.addFolders("Old", "Other")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.afterDelete = { imapStore.beforeReadingFolders = { throw MessagingException("offline") } }

        val outcome = testSubject.delete("Old")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Other")
        assertThat(testSubject.canDelete("Old")).isFalse()
        assertThat(testSubject.canDelete("Other")).isTrue()
        assertThat(imapStore.subscriptions).doesNotContain("Old")
    }

    @Test
    fun `refresh should unsubscribe a deleted folder that could not be unsubscribed before`() {
        for (onUnsubscribe in listOf({ false }, { throw MessagingException("connection lost") })) {
            val imapStore = FakeRenamingImapStore().apply {
                addFolders("Old")
                this.onUnsubscribe = onUnsubscribe
            }
            val backendStorage = InMemoryBackendStorage(logger)
            val refresh = { CommandRefreshFolderList(backendStorage, imapStore, logger).refreshFolderList() }
            refresh()
            val testSubject = CommandDeleteFolder(backendStorage, imapStore, logger)

            val outcome = testSubject.delete("Old")
            val subscriptionsWhilePending = imapStore.subscriptions.toSet()
            imapStore.onUnsubscribe = { true }
            refresh()

            assertThat(outcome).isEqualTo(DONE)
            assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
            assertThat(subscriptionsWhilePending).containsExactlyInAnyOrder("INBOX", "Old")
            assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
        }
    }

    @Test
    fun `refresh should leave the subscription of a deleted folder whose name is in use again`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onUnsubscribe = { false }
        testSubject.delete("Old")
        imapStore.onUnsubscribe = { true }
        imapStore.addFolders("Old")

        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Old")
    }

    @Test
    fun `delete should not log folder names`() {
        imapStore.addFolders("OldSecret", "OtherSecret")
        val testSubject = createTestSubjectAfterRefresh()
        logger.events.clear()

        testSubject.delete("OldSecret")
        imapStore.onDelete = { false }
        testSubject.delete("OtherSecret")

        assertThat(logger.events.filter { "Secret" in it.message }).isEmpty()
    }

    private fun createTestSubjectAfterRefresh(): CommandDeleteFolder {
        refreshFolderList()
        return CommandDeleteFolder(backendStorage, imapStore, logger)
    }

    private fun refreshFolderList() {
        CommandRefreshFolderList(backendStorage, imapStore, logger).refreshFolderList()
    }

    private fun assertRejected(outcome: Outcome<RemoteFolderChangeOutcome.Success, Error>) {
        assertThat(outcome).isInstanceOf<Outcome.Failure<Error>>()
        assertThat((outcome as Outcome.Failure).error).isInstanceOf<Error.Rejected>()
        assertThat(imapStore.deleteCommands).isEmpty()
    }

    private fun assertNothingDeleted(serverId: String) {
        assertThat(imapStore.deleteCommands).isEmpty()
        assertThat(backendStorage.getFolderServerIds()).contains(serverId)
        assertThat(imapStore.subscriptions).contains(serverId)
    }

    private companion object {
        val DONE = Outcome.success(RemoteFolderChangeOutcome.Success.Done)
    }
}
