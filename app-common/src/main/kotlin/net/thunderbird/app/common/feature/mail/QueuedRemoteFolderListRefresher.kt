package net.thunderbird.app.common.feature.mail

import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import net.thunderbird.backend.api.folder.RemoteFolderListRefreshError
import net.thunderbird.backend.api.folder.RemoteFolderListRefresher
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.feature.account.AccountId

/**
 * Refreshes the folder list as a command in `MessagingController`'s queue. Mail syncs refresh it there too, and most
 * backends don't support two refreshes at the same time: both could create the same folder.
 *
 * [enqueueRefresh] queues the refresh and, when it's done, calls its second argument with what went wrong, if anything.
 */
class QueuedRemoteFolderListRefresher(
    private val enqueueRefresh: (AccountId, onFinished: (Exception?) -> Unit) -> Unit,
) : RemoteFolderListRefresher {
    /** Returns when the queued refresh is done. When the caller is cancelled, the refresh still runs. */
    override suspend fun refresh(accountId: AccountId): Outcome<Unit, RemoteFolderListRefreshError> {
        val failure = suspendCancellableCoroutine<Exception?> { continuation ->
            enqueueRefresh(accountId) { failure -> continuation.resume(failure) }
        }
        return if (failure == null) {
            Outcome.success(Unit)
        } else {
            Outcome.failure(RemoteFolderListRefreshError(failure.message ?: "Unknown error"))
        }
    }
}
