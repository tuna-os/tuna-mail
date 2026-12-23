package net.thunderbird.app.common.feature.mail

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.thunderbird.backend.api.folder.RemoteFolderListRefreshError
import net.thunderbird.backend.api.folder.RemoteFolderListRefresher
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

private const val TAG = "BackendRemoteFolderListRefresher"

/**
 * Refreshes the folder list through the account's backend, like `MessagingController.refreshFolderList`, but reports
 * whether it worked. [refreshBackend] has the account's backend refresh the list and returns its path delimiter, if
 * any.
 */
class BackendRemoteFolderListRefresher(
    private val accountManager: LegacyAccountManager,
    private val logger: Logger,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val refreshBackend: (AccountId) -> FolderPathDelimiter?,
) : RemoteFolderListRefresher {
    override suspend fun refresh(accountId: AccountId): Outcome<Unit, RemoteFolderListRefreshError> =
        withContext(ioDispatcher) {
            try {
                refreshBlocking(accountId)
                Outcome.success(Unit)
            } catch (e: MessagingException) {
                refreshFailure(accountId, e)
            } catch (e: IllegalStateException) {
                // The account is gone, or its type has no backend.
                refreshFailure(accountId, e)
            }
        }

    private fun refreshBlocking(accountId: AccountId) {
        val folderPathDelimiter = refreshBackend(accountId)
        accountManager.updateSync(accountId) { account ->
            val updatedAccount = if (folderPathDelimiter.isNullOrEmpty()) {
                account
            } else {
                account.updateFolderDelimiter(folderPathDelimiter)
            }
            updatedAccount.updateLastFolderListRefreshTime(currentTimeMillis())
        }
    }

    private fun refreshFailure(
        accountId: AccountId,
        cause: Exception,
    ): Outcome<Unit, RemoteFolderListRefreshError> {
        logger.error(TAG, cause) { "Could not refresh the folder list for account $accountId" }
        return Outcome.failure(RemoteFolderListRefreshError(cause.message ?: "Unknown error"))
    }
}
