package org.tunaos.mail.backend.folders

import net.thunderbird.core.common.exception.MessagingException

/**
 * What [RemoteFolderTree] needs from a provider whose SDK describes a folder as [F]. The suspending functions are
 * requests to the provider and fail with a [MessagingException].
 */
interface RemoteFolderProvider<F> {
    /** The provider's name, for the reason of a failed change. */
    val name: String

    /** Every folder of the account. */
    suspend fun list(): List<F>

    /** Creates the folder [name] in the folder [parentId], or at the top when that is null. */
    suspend fun create(name: String, parentId: String?)

    /** Renames the folder [id] to the single name [name]. */
    suspend fun rename(id: String, name: String)

    /** Deletes the folder [id] with the folders below it. */
    suspend fun delete(id: String)

    fun toNode(folder: F): RemoteFolderNode

    /** Called with the folders the store now mirrors, for what the provider keeps about them itself. */
    fun onMirrored(folders: List<F>)

    /** Called when the change [what] ("create", "rename" or "delete") failed with [cause], to log it. */
    fun onChangeFailed(what: String, cause: MessagingException)
}
