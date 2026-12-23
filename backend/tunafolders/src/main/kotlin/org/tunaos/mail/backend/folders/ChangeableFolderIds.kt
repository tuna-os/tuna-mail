package org.tunaos.mail.backend.folders

import com.fsck.k9.backend.api.BackendStorage

/**
 * The server ids of the folders the user may rename or delete, kept in the store so they are known after a restart.
 * Reading and replacing them exclude each other, so a slow first read can't put old ids over newer ones.
 */
internal class ChangeableFolderIds(private val backendStorage: BackendStorage) {
    private var cachedIds: Set<String>? = null

    /** False for every id until [replace] was called for this store. */
    @Synchronized
    operator fun contains(folderServerId: String): Boolean {
        val folderIds = cachedIds ?: load()?.also { cachedIds = it }
        return folderIds != null && folderServerId in folderIds
    }

    @Synchronized
    fun replace(folderIds: Set<String>) {
        backendStorage.setExtraString(EXTRA_CHANGEABLE_FOLDER_IDS, folderIds.joinToString(LIST_SEPARATOR))
        cachedIds = folderIds
    }

    private fun load(): Set<String>? =
        backendStorage.getExtraString(EXTRA_CHANGEABLE_FOLDER_IDS)
            ?.split(LIST_SEPARATOR)
            ?.filterTo(mutableSetOf()) { it.isNotEmpty() }

    private companion object {
        const val EXTRA_CHANGEABLE_FOLDER_IDS = "changeableFolderIds"
        const val LIST_SEPARATOR = "\n"
    }
}
