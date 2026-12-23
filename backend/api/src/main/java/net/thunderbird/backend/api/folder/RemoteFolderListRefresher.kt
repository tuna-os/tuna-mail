package net.thunderbird.backend.api.folder

import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.feature.account.AccountId

/** Brings the account's stored folder list up to date with the server. */
fun interface RemoteFolderListRefresher {
    /** Asks the server for the account's folders and stores them. Safe to call from the main thread. */
    suspend fun refresh(accountId: AccountId): Outcome<Unit, RemoteFolderListRefreshError>
}

/** The server refused or the call failed; the stored folder list may be out of date. */
data class RemoteFolderListRefreshError(val reason: String)
