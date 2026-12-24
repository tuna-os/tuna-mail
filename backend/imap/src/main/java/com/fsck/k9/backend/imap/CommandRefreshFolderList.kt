package com.fsck.k9.backend.imap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.store.imap.FolderListItem
import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

private const val TAG = "CommandRefreshFolderList"

internal class CommandRefreshFolderList(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger,
) {

    private val renameableFolders = RenameableFolders(backendStorage)
    private val unsettledRenames = UnsettledRenames(backendStorage, imapStore, logger)

    fun refreshFolderList(): FolderPathDelimiter? {
        logger.verbose(TAG) { "refreshFolderList() called" }
        val folderList = unsettledRenames.settle(imapStore.getNormalizedFolderList())
        val foldersOnServer = folderList.folders.toLegacyFolderList()
        val oldFolderServerIds = backendStorage.getFolderServerIds()

        backendStorage.updateFolders {
            val foldersToCreate = mutableListOf<FolderInfo>()
            for (folder in foldersOnServer) {
                if (folder.serverId !in oldFolderServerIds) {
                    foldersToCreate.add(
                        FolderInfo(
                            serverId = folder.serverId,
                            name = folder.name,
                            type = folder.type,
                        ),
                    )
                } else {
                    changeFolder(folderServerId = folder.serverId, name = folder.name, type = folder.type)
                }
            }

            logger.verbose(TAG) { "refreshFolderList: foldersToCreate = $foldersToCreate" }
            createFolders(foldersToCreate)

            val newFolderServerIds = foldersOnServer.map { it.serverId }
            val removedFolderServerIds = oldFolderServerIds - newFolderServerIds
            logger.verbose(TAG) { "refreshFolderList: folders to remove = $removedFolderServerIds" }
            deleteFolders(removedFolderServerIds)
        }
        renameableFolders.update(folderList)
        return folderList.delimiter
    }
}

private fun List<FolderListItem>.toLegacyFolderList(): List<LegacyFolderListItem> {
    return this
        .map { LegacyFolderListItem(serverId = it.serverId, name = it.name, type = it.type) }
}

private data class LegacyFolderListItem(
    val serverId: String,
    val name: String,
    val type: FolderType,
)
