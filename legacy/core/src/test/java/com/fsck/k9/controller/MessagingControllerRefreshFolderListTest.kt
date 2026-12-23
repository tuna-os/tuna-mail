package com.fsck.k9.controller

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import assertk.assertions.single
import com.fsck.k9.FakeLegacyAccount
import com.fsck.k9.K9RobolectricTest
import com.fsck.k9.backend.BackendManager
import com.fsck.k9.backend.api.Backend
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.thunderbird.backend.api.BackendFactory
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.core.android.account.LegacyAccount
import net.thunderbird.core.android.account.fake.FakeLegacyAccountManager
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.core.common.mail.Protocols
import net.thunderbird.core.featureflag.FeatureFlagResult
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.mail.folder.FolderIdFactory
import net.thunderbird.feature.notification.testing.fake.FakeNotificationManager
import net.thunderbird.legacy.core.StubLocalDeleteOperationDecider
import net.thunderbird.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider
import net.thunderbird.legacy.core.mailstore.folder.FakeOutboxFolderManager
import org.junit.After
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment

class MessagingControllerRefreshFolderListTest : K9RobolectricTest() {
    private val account = FakeLegacyAccount.create()
    private val accountManager = FakeLegacyAccountManager(listOf(account))

    private var onRefreshFolderList: () -> String? = { null }
    private val backend = mock<Backend> {
        on { refreshFolderList() } doAnswer { onRefreshFolderList() }
    }
    private val backendManager = BackendManager(
        backendFactories = mapOf(
            Protocols.IMAP to object : BackendFactory {
                override fun createBackend(accountId: AccountId): Backend = backend
            },
        ),
        accountManager = accountManager,
    )

    private val testSubject = MessagingController(
        RuntimeEnvironment.getApplication(),
        mock(),
        mock(),
        mock(),
        backendManager,
        mock(),
        mock(),
        StubLocalDeleteOperationDecider(),
        FakeLocalMessageUidPrefixProvider(),
        emptyList(),
        { FeatureFlagResult.Disabled },
        TestLogger(),
        TestLogger(),
        FakeNotificationManager(
            emitOnSend = { error("Unexpected notification") },
            emitOnDismissNotification = { error("Unexpected notification dismissal") },
            emitOnDismissId = { error("Unexpected notification dismissal") },
        ),
        FakeOutboxFolderManager(OUTBOX_FOLDER_ID),
        accountManager,
    )

    @After
    fun tearDown() {
        testSubject.stop()
    }

    @Test
    fun `refreshFolderListSynchronous should keep account changes made during the refresh`() {
        // Arrange
        onRefreshFolderList = {
            // Simulates SpecialFolderUpdater saving special folders while the folder list is refreshed
            accountManager.replace(account.copy(inboxFolderId = INBOX_FOLDER_ID, trashFolderId = TRASH_FOLDER_ID))
            NEW_FOLDER_PATH_DELIMITER
        }

        // Act
        testSubject.refreshFolderListSynchronous(account.id)

        // Assert
        assertThat(accountManager.savedAccounts).single().all {
            prop(LegacyAccount::inboxFolderId).isEqualTo(INBOX_FOLDER_ID)
            prop(LegacyAccount::trashFolderId).isEqualTo(TRASH_FOLDER_ID)
            prop(LegacyAccount::folderPathDelimiter).isEqualTo(NEW_FOLDER_PATH_DELIMITER)
        }
    }

    @Test
    fun `refreshFolderList should wait for a refresh that is already running`() {
        // Arrange
        val events = CopyOnWriteArrayList<String>()
        val firstRefreshStarted = CountDownLatch(1)
        val finishFirstRefresh = CountDownLatch(1)
        val allFinished = CountDownLatch(2)
        onRefreshFolderList = {
            events += "start"
            if (firstRefreshStarted.count > 0) {
                firstRefreshStarted.countDown()
                finishFirstRefresh.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
            events += "end"
            null
        }

        // Act
        testSubject.refreshFolderList(account.id) { allFinished.countDown() }
        firstRefreshStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        testSubject.refreshFolderList(account.id) { allFinished.countDown() }
        // Leaves the second refresh time to start, which it must not do yet.
        Thread.sleep(OVERLAP_WINDOW_MILLIS)
        finishFirstRefresh.countDown()
        val isFinished = allFinished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)

        // Assert
        assertThat(isFinished).isTrue()
        assertThat(events).containsExactly("start", "end", "start", "end")
    }

    @Test
    fun `refreshFolderList should report success`() {
        // Act
        val failure = refreshFolderListAndWait(account.id)

        // Assert
        assertThat(failure).isNull()
        assertThat(accountManager.savedAccounts).hasSize(1)
    }

    @Test
    fun `refreshFolderList should report a failed server request`() {
        // Arrange
        onRefreshFolderList = { throw MessagingException("offline") }

        // Act
        val failure = refreshFolderListAndWait(account.id)

        // Assert
        assertThat(failure).isNotNull().isInstanceOf<MessagingException>().hasMessage("offline")
        assertThat(accountManager.savedAccounts).isEmpty()
    }

    @Test
    fun `refreshFolderList should report a missing account`() {
        // Act
        val failure = refreshFolderListAndWait(AccountIdFactory.create())

        // Assert
        assertThat(failure).isNotNull().isInstanceOf<IllegalStateException>()
    }

    private fun refreshFolderListAndWait(accountId: AccountId): Exception? {
        val result = CompletableFuture<Exception?>()
        testSubject.refreshFolderList(accountId) { failure -> result.complete(failure) }
        return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
        const val OVERLAP_WINDOW_MILLIS = 200L
        val OUTBOX_FOLDER_ID = FolderIdFactory.create()
        val INBOX_FOLDER_ID = FolderIdFactory.create()
        val TRASH_FOLDER_ID = FolderIdFactory.create()
        const val NEW_FOLDER_PATH_DELIMITER = "."
    }
}
