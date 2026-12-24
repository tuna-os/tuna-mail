package com.fsck.k9.backend.imap

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import com.fsck.k9.mail.AuthType
import com.fsck.k9.mail.ConnectionSecurity
import com.fsck.k9.mail.ServerSettings
import com.fsck.k9.mail.power.PowerManager
import com.fsck.k9.mail.power.WakeLock
import com.fsck.k9.mail.ssl.TrustedSocketFactory
import com.fsck.k9.mail.store.imap.IdleRefreshManager
import com.fsck.k9.mail.store.imap.IdleRefreshTimer
import com.fsck.k9.mail.transport.smtp.SmtpTransport
import java.net.Socket
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test

private const val RENAME_HEAD_START_MILLIS = 500L

class ImapBackendTest {
    private val logger = TestLogger()
    private val backendStorage = InMemoryBackendStorage(logger)
    private val imapStore = FakeRenamingImapStore().apply { addFolders("Work", "Work.Old") }

    @Test
    fun `refreshed folder should be renameable, also by a new backend on the same storage`() = runTest {
        createBackend().refreshFolderList()
        val testSubject = createBackend()

        val canRename = testSubject.canRename("Work.Old")
        val outcome = testSubject.rename("Work.Old", "New")

        assertThat(canRename).isTrue()
        assertThat(testSubject.folderPathDelimiter).isEqualTo(".")
        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Work", "Work.New")
    }

    @Test
    fun `refresh that read the folder list before a rename should not undo the rename`() {
        val testSubject = createBackend()
        testSubject.refreshFolderList()
        val localFolder = backendStorage.getFolder("Work.Old")
        lateinit var renameThread: Thread
        imapStore.afterReadingFolders = {
            imapStore.afterReadingFolders = {}
            renameThread = thread {
                runBlocking { testSubject.rename("Work.Old", "New") }
            }
            // The rename has to wait for this refresh, so this times out. Otherwise it would be done by now.
            renameThread.join(RENAME_HEAD_START_MILLIS)
        }

        testSubject.refreshFolderList()
        renameThread.join()

        assertThat(backendStorage.getFolder("Work.New")).isSameInstanceAs(localFolder)
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Work", "Work.New")
    }

    @Test
    fun `canDelete after a refresh should not use the network`() {
        createBackend().refreshFolderList()
        imapStore.isOffline = true
        val testSubject = createBackend()

        val deletableServerIds = listOf("INBOX", "Work", "Work.Old", "Unknown").filter { testSubject.canDelete(it) }

        assertThat(deletableServerIds).containsExactly("Work.Old")
    }

    @Test
    fun `delete should remove an empty folder`() = runTest {
        val testSubject = createBackend()
        testSubject.refreshFolderList()

        val outcome = testSubject.delete("Work.Old")

        assertThat(outcome).isEqualTo(Outcome.success(RemoteFolderChangeOutcome.Success.Done))
        assertThat(backendStorage.getFolderServerIds()).containsExactlyInAnyOrder("INBOX", "Work")
    }

    private fun createBackend() = ImapBackend(
        accountId = "account-id",
        backendStorage = backendStorage,
        imapStore = imapStore,
        powerManager = UnusedPowerManager,
        idleRefreshManager = UnusedIdleRefreshManager,
        pushConfigProvider = FakeImapPushConfigProvider,
        smtpTransport = createSmtpTransport(),
        logger = logger,
    )

    private fun createSmtpTransport() = SmtpTransport(
        serverSettings = ServerSettings(
            type = "smtp",
            host = "smtp.domain.example",
            port = 587,
            connectionSecurity = ConnectionSecurity.NONE,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = null,
            clientCertificateAlias = null,
        ),
        trustedSocketFactory = UnusedTrustedSocketFactory,
        oauthTokenProvider = null,
        logger = logger,
    )
}

private object UnusedTrustedSocketFactory : TrustedSocketFactory {
    override fun createSocket(socket: Socket?, host: String, port: Int, clientCertificateAlias: String?): Socket =
        throw UnsupportedOperationException("not implemented")
}

private object UnusedPowerManager : PowerManager {
    override fun newWakeLock(tag: String): WakeLock = throw UnsupportedOperationException("not implemented")
}

private object UnusedIdleRefreshManager : IdleRefreshManager {
    override fun startTimer(timeout: Long, callback: () -> Unit): IdleRefreshTimer =
        throw UnsupportedOperationException("not implemented")

    override fun resetTimers() = Unit
}

private object FakeImapPushConfigProvider : ImapPushConfigProvider {
    override val maxPushFoldersFlow: Flow<Int> = flowOf(0)
    override val idleRefreshMinutesFlow: Flow<Int> = flowOf(0)
}
