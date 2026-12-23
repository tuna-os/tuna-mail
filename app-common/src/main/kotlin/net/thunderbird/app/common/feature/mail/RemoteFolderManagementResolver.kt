package net.thunderbird.app.common.feature.mail

import kotlinx.coroutines.flow.firstOrNull
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.feature.account.AccountId

/**
 * Resolves the folder-management capabilities implemented by the account's backend.
 */
class RemoteFolderRenamerResolver(
    private val accountManager: LegacyAccountManager,
    private val backendFolderRenamer: (AccountId) -> RemoteFolderRenamer? = { null },
) : RemoteFolderRenamer.Factory {
    override suspend fun create(accountId: AccountId): RemoteFolderRenamer {
        requireAccountExists(accountId)
        return backendFolderRenamer(accountId) ?: NoOpRemoteFolderRenamer
    }

    private suspend fun requireAccountExists(accountId: AccountId) {
        accountManager.observeById(accountId).firstOrNull()
            ?: error("Account not found: $accountId")
    }
}

/**
 * Resolves the folder-management capabilities implemented by the account's backend.
 */
class RemoteFolderDeleterResolver(
    private val accountManager: LegacyAccountManager,
    private val backendFolderDeleter: (AccountId) -> RemoteFolderDeleter? = { null },
) : RemoteFolderDeleter.Factory {
    override suspend fun create(accountId: AccountId): RemoteFolderDeleter {
        requireAccountExists(accountId)
        return backendFolderDeleter(accountId) ?: NoOpRemoteFolderDeleter
    }

    private suspend fun requireAccountExists(accountId: AccountId) {
        accountManager.observeById(accountId).firstOrNull()
            ?: error("Account not found: $accountId")
    }
}
