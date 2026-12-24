package com.fsck.k9.backend.imap

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotSameInstanceAs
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
    fun `rename should move the subscription to the new name`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()

        testSubject.rename("Old", "New")

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New")
    }

    @Test
    fun `rename of an unsubscribed folder should not subscribe it`() {
        imapStore.addFolders("Old")
        imapStore.subscriptions -= "Old"
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")

        val outcomes = listOf(testSubject.rename("Old", "New"), testSubject.rename("New", "Newer"))
        refreshFolderList()

        assertThat(outcomes).containsExactly(DONE, DONE)
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
        assertThat(backendStorage.getFolder("Newer")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `refresh should not subscribe an unsubscribed folder of a rename whose outcome was unknown`() {
        imapStore.addFolders("Old")
        imapStore.subscriptions -= "Old"
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        loseConnectionAfterRename()
        testSubject.rename("Old", "New")
        imapStore.beforeReadingFolders = {}

        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `rename should not be sent if the server does not tell whether the folder is subscribed`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.beforeReadingSubscription = { throw MessagingException("refused or connection lost") }

        val outcome = testSubject.rename("Old", "New")
        refreshFolderList()

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("refused or connection lost")))
        assertThat(imapStore.renames).isEmpty()
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Old")
        assertThat(backendStorage.getFolder("Old")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `refresh should keep a renamed folder whose new name could not be subscribed`() {
        for (onSubscribe in listOf({ false }, { throw MessagingException("connection lost") })) {
            val imapStore = FakeRenamingImapStore().apply {
                isSubscribedFoldersOnly = true
                addFolders("Old")
                this.onSubscribe = onSubscribe
            }
            val backendStorage = InMemoryBackendStorage(logger)
            val refresh = { CommandRefreshFolderList(backendStorage, imapStore, logger).refreshFolderList() }
            refresh()
            val localFolder = backendStorage.getFolder("Old")
            val testSubject = CommandRenameFolder(backendStorage, imapStore, logger)

            val outcome = testSubject.rename("Old", "New")
            repeat(2) { refresh() }

            assertThat(outcome).isEqualTo(DONE)
            assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Old")
            assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
            assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "New")
            assertThat(testSubject.canRename("New")).isTrue()
        }
    }

    @Test
    fun `refresh should subscribe to a renamed folder that could not be subscribed before`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.onSubscribe = { false }
        testSubject.rename("Old", "New")
        imapStore.onSubscribe = { true }

        repeat(2) { refreshFolderList() }

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New")
        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `refresh should unsubscribe an old name that could not be unsubscribed before`() {
        for (onUnsubscribe in listOf({ false }, { throw MessagingException("connection lost") })) {
            val imapStore = FakeRenamingImapStore().apply {
                addFolders("Old")
                this.onUnsubscribe = onUnsubscribe
            }
            val backendStorage = InMemoryBackendStorage(logger)
            val refresh = { CommandRefreshFolderList(backendStorage, imapStore, logger).refreshFolderList() }
            refresh()
            val testSubject = CommandRenameFolder(backendStorage, imapStore, logger)

            val outcome = testSubject.rename("Old", "New")
            refresh()
            val subscriptionsWhilePending = imapStore.subscriptions.toSet()
            imapStore.onUnsubscribe = { true }
            refresh()

            assertThat(outcome).isEqualTo(DONE)
            assertThat(subscriptionsWhilePending).containsExactlyInAnyOrder("INBOX", "Old", "New")
            assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New")
        }
    }

    @Test
    fun `old name should stay queued if the server also refuses to tell whether it is subscribed`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onUnsubscribe = {
            imapStore.beforeReadingSubscription = { throw MessagingException("refused") }
            false
        }
        testSubject.rename("Old", "New")
        imapStore.onUnsubscribe = { true }

        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New")
    }

    @Test
    fun `new command on the same storage should unsubscribe an old name left by an earlier one`() {
        imapStore.addFolders("Old", "Other")
        val earlierCommand = createTestSubjectAfterRefresh()
        imapStore.onUnsubscribe = { false }
        earlierCommand.rename("Old", "New")
        imapStore.onUnsubscribe = { true }
        val testSubject = CommandRenameFolder(backendStorage, imapStore, logger)

        testSubject.rename("Other", "Another")

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New", "Another")
    }

    @Test
    fun `refresh should not subscribe the new name again while the old one can't be unsubscribed`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onUnsubscribe = { false }
        testSubject.rename("Old", "New")
        imapStore.subscriptions -= "New"

        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Old")
        assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
    }

    @Test
    fun `refresh should leave the subscription of an old name that is in use again`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onUnsubscribe = { false }
        testSubject.rename("Old", "New")
        imapStore.onUnsubscribe = { true }
        imapStore.addFolders("Old")

        refreshFolderList()
        imapStore.serverFolders.removeAll { it.serverId == "Old" }
        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Old", "New")
    }

    @Test
    fun `refresh should not unsubscribe again if the server refuses because the old name is not subscribed`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        var unsubscribeCount = 0
        imapStore.onUnsubscribe = {
            unsubscribeCount++
            false
        }
        testSubject.rename("Old", "New")
        imapStore.subscriptions -= "Old"

        repeat(2) { refreshFolderList() }

        // Once by the rename and once by the first refresh.
        assertThat(unsubscribeCount).isEqualTo(2)
    }

    @Test
    fun `refresh should unsubscribe the old name if the new folder was deleted before it was subscribed`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onSubscribe = { false }
        testSubject.rename("Old", "New")
        imapStore.serverFolders.removeAll { it.serverId == "New" }

        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
    }

    @Test
    fun `refresh should remove a renamed folder that was unsubscribed or deleted later`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old", "Old2")
        val testSubject = createTestSubjectAfterRefresh()
        testSubject.rename("Old", "Unsubscribed")
        imapStore.onSubscribe = { false }
        testSubject.rename("Old2", "Deleted")
        imapStore.subscriptions -= "Unsubscribed"
        imapStore.serverFolders.removeAll { it.serverId == "Deleted" }

        refreshFolderList()

        assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
    }

    @Test
    fun `folder renamed twice without a subscription should be kept and subscribed later`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.onSubscribe = { false }
        testSubject.rename("Old", "New")

        val outcome = testSubject.rename("New", "Newer")
        refreshFolderList()
        imapStore.onSubscribe = { true }
        refreshFolderList()

        assertThat(outcome).isEqualTo(DONE)
        assertThat(backendStorage.getFolder("Newer")).isSameInstanceAs(localFolder)
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Newer")
    }

    @Test
    fun `refresh should not subscribe again if the server refuses because the new name is already subscribed`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        var isFirstCall = true
        imapStore.onSubscribe = {
            if (isFirstCall) {
                isFirstCall = false
                imapStore.subscriptions += "New"
                throw MessagingException("connection lost")
            }
            false
        }
        testSubject.rename("Old", "New")

        repeat(2) { refreshFolderList() }
        val subscriptionsAfterRename = imapStore.subscriptions.toSet()
        imapStore.subscriptions -= "New"
        refreshFolderList()

        assertThat(subscriptionsAfterRename).containsExactlyInAnyOrder("INBOX", "New")
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX")
        assertThat(backendStorage.getFolderServerIds()).containsExactly("INBOX")
    }

    @Test
    fun `refresh should keep a folder renamed twice if the app was stopped while completing the second rename`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.onSubscribe = { false }
        testSubject.rename("Old", "New")
        testSubject.rename("New", "Newer")
        // As if the app had been stopped just before it forgot the started rename.
        backendStorage.setExtraString("imapStartedFolderRename", "New\tNewer\tfalse")

        refreshFolderList()
        val localFolderAfterInterruption = backendStorage.getFolder("Newer")
        imapStore.onSubscribe = { true }
        refreshFolderList()

        assertThat(localFolderAfterInterruption).isSameInstanceAs(localFolder)
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Newer")
    }

    @Test
    fun `folder renamed twice should not leave a subscription whose answer was lost`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onSubscribe = {
            imapStore.subscriptions += "New"
            throw MessagingException("connection lost")
        }
        testSubject.rename("Old", "New")
        // The second rename first tries to subscribe to "New" again.
        imapStore.onSubscribe = {
            imapStore.onSubscribe = { true }
            throw MessagingException("connection lost")
        }

        testSubject.rename("New", "Newer")
        refreshFolderList()

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Newer")
    }

    @Test
    fun `folder renamed back to its subscribed name should stay subscribed`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        imapStore.onSubscribe = { false }
        testSubject.rename("Old", "New")
        imapStore.onSubscribe = { true }

        testSubject.rename("New", "Old")

        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "Old")
    }

    @Test
    fun `rename should reject a folder whose subfolder is hidden`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Work", "Work.Unsubscribed", "Office")
        imapStore.subscriptions -= "Work.Unsubscribed"
        imapStore.nonSelectableNames += "Office.NonSelectable"
        val testSubject = createTestSubjectAfterRefresh()

        for (serverId in listOf("Work", "Office")) {
            assertRejected(testSubject.rename(serverId, "New"))
            assertThat(testSubject.canRename(serverId)).isFalse()
        }
    }

    @Test
    fun `rename should reject the name of a hidden folder`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old", "Unsubscribed")
        imapStore.subscriptions -= "Unsubscribed"
        imapStore.nonSelectableNames += "NonSelectable"
        val testSubject = createTestSubjectAfterRefresh()

        assertRejected(testSubject.rename("Old", "Unsubscribed"))
        assertRejected(testSubject.rename("Old", "NonSelectable"))
    }

    @Test
    fun `rename whose answer was lost should succeed if the server renamed the folder`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.afterRename = { throw MessagingException("connection lost") }

        val outcome = testSubject.rename("Old", "New")
        refreshFolderList()

        assertThat(outcome).isEqualTo(DONE)
        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New")
    }

    @Test
    fun `refresh should keep the local folder of a rename whose outcome was unknown`() {
        imapStore.isSubscribedFoldersOnly = true
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        loseConnectionAfterRename()

        val outcome = testSubject.rename("Old", "New")
        imapStore.beforeReadingFolders = {}
        repeat(2) { refreshFolderList() }

        assertThat(outcome).isEqualTo(Outcome.failure(Error.Failed("connection lost")))
        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "New")
        assertThat(imapStore.subscriptions).containsExactlyInAnyOrder("INBOX", "New")
    }

    @Test
    fun `rename tried again after an unknown outcome should succeed`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        loseConnectionAfterRename()
        testSubject.rename("Old", "New")
        imapStore.beforeReadingFolders = {}

        val outcome = testSubject.rename("Old", "New")

        assertThat(outcome).isEqualTo(DONE)
        assertThat(imapStore.renames).containsExactly("Old" to "New")
        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
        assertThat(testSubject.canRename("New")).isTrue()
    }

    @Test
    fun `refresh should keep the local folder if the server renames it after the connection was lost`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.onRename = { throw MessagingException("timeout") }
        testSubject.rename("Old", "New")
        imapStore.renameOnServer("Old", "New")

        refreshFolderList()

        assertThat(backendStorage.getFolder("New")).isSameInstanceAs(localFolder)
    }

    @Test
    fun `failed rename should not affect folders the server changes later`() {
        imapStore.addFolders("Old")
        val testSubject = createTestSubjectAfterRefresh()
        val localFolder = backendStorage.getFolder("Old")
        imapStore.onRename = { throw MessagingException("offline") }
        testSubject.rename("Old", "New")
        refreshFolderList()
        imapStore.renameOnServer("Old", "New")

        refreshFolderList()

        assertThat(backendStorage.getFolder("New")).isNotSameInstanceAs(localFolder)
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

    /** The server renames the folder, but neither the answer nor the folder list arrives. */
    private fun loseConnectionAfterRename() {
        imapStore.afterRename = {
            imapStore.beforeReadingFolders = { throw MessagingException("still offline") }
            throw MessagingException("connection lost")
        }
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
