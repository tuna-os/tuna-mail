package net.thunderbird.app.common.feature.mail

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.thunderbird.backend.api.folder.RemoteFolderListRefreshError
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.android.account.fake.FakeLegacyAccountManager
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

class BackendRemoteFolderListRefresherTest {
    private val account = FakeData.legacyAccount.copy(folderPathDelimiter = "/", lastFolderListRefreshTime = 0)
    private val accountManager = FakeLegacyAccountManager(listOf(account))

    @Test
    fun `refresh asks the backend and remembers the delimiter and the time`() = runTest {
        val refreshedAccountIds = mutableListOf<AccountId>()
        val testSubject = createTestSubject { accountId ->
            refreshedAccountIds += accountId
            "."
        }

        val outcome = testSubject.refresh(account.id)

        assertThat(outcome).isEqualTo(Outcome.success(Unit))
        assertThat(refreshedAccountIds).containsExactly(account.id)
        assertThat(accountManager.findById(account.id))
            .isEqualTo(account.copy(folderPathDelimiter = ".", lastFolderListRefreshTime = NOW))
    }

    @Test
    fun `refresh keeps the delimiter when the backend has none`() = runTest {
        val testSubject = createTestSubject { null }

        testSubject.refresh(account.id)

        assertThat(accountManager.findById(account.id)).isEqualTo(account.copy(lastFolderListRefreshTime = NOW))
    }

    @Test
    fun `refresh reports a failed server request and leaves the account as it is`() = runTest {
        val testSubject = createTestSubject { throw MessagingException("offline") }

        val outcome = testSubject.refresh(account.id)

        assertThat(outcome).isEqualTo(Outcome.failure(RemoteFolderListRefreshError("offline")))
        assertThat(accountManager.savedAccounts).isEmpty()
    }

    @Test
    fun `refresh reports an account without a backend`() = runTest {
        val testSubject = createTestSubject { error("Account not found") }

        val outcome = testSubject.refresh(account.id)

        assertThat(outcome).isEqualTo(Outcome.failure(RemoteFolderListRefreshError("Account not found")))
    }

    private fun TestScope.createTestSubject(refreshBackend: (AccountId) -> FolderPathDelimiter?) =
        BackendRemoteFolderListRefresher(
            accountManager = accountManager,
            logger = TestLogger(),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            currentTimeMillis = { NOW },
            refreshBackend = refreshBackend,
        )

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
