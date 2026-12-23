package net.thunderbird.app.common.feature.mail

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.backend.api.folder.RemoteFolderListRefreshError
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory

@OptIn(ExperimentalCoroutinesApi::class)
class QueuedRemoteFolderListRefresherTest {
    private val accountId = AccountIdFactory.create()
    private val queue = mutableListOf<Pair<AccountId, (Exception?) -> Unit>>()
    private val testSubject = QueuedRemoteFolderListRefresher { accountId, onFinished ->
        queue += accountId to onFinished
    }

    @Test
    fun `refresh succeeds once the queued refresh is done`() = runTest {
        val outcome = async { testSubject.refresh(accountId) }
        runCurrent()
        val isCompletedWhileQueued = outcome.isCompleted
        finishRefresh(failure = null)

        assertThat(isCompletedWhileQueued).isFalse()
        assertThat(outcome.await()).isEqualTo(Outcome.success(Unit))
        assertThat(queue.map { it.first }).containsExactly(accountId)
    }

    @Test
    fun `refresh reports what went wrong`() = runTest {
        val outcome = async { testSubject.refresh(accountId) }
        runCurrent()
        finishRefresh(MessagingException("offline"))

        assertThat(outcome.await()).isEqualTo(Outcome.failure(RemoteFolderListRefreshError("offline")))
    }

    @Test
    fun `a queued refresh can finish after the caller is cancelled`() = runTest {
        val refresh = launch { testSubject.refresh(accountId) }
        runCurrent()
        refresh.cancel()
        runCurrent()

        finishRefresh(failure = null)

        assertThat(queue.map { it.first }).containsExactly(accountId)
    }

    private fun finishRefresh(failure: Exception?) = queue.single().second(failure)
}
