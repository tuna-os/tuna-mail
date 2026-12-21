package net.thunderbird.feature.mail.message.list.internal.domain.usecase

import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.createFolder
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.folders.FolderServerId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import net.thunderbird.backend.api.BackendStorageFactory
import net.thunderbird.backend.api.folder.RemoteFolderCreationOutcome
import net.thunderbird.backend.api.folder.RemoteFolderCreator
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.FolderId
import net.thunderbird.feature.mail.folder.FolderType
import net.thunderbird.feature.mail.folder.api.RemoteFolder
import net.thunderbird.feature.mail.folder.api.SpecialFolderSelection
import net.thunderbird.feature.mail.folder.api.SpecialFolderUpdater
import net.thunderbird.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import net.thunderbird.feature.mail.message.list.domain.CreateArchiveFolderOutcome
import net.thunderbird.feature.mail.message.list.domain.DomainContract
import com.fsck.k9.mail.FolderType as LegacyFolderType

internal class CreateArchiveFolder(
    private val accountManager: LegacyAccountManager,
    private val backendStorageFactory: BackendStorageFactory,
    private val remoteFolderCreatorFactory: RemoteFolderCreator.Factory,
    private val specialFolderUpdaterFactory: SpecialFolderUpdater.Factory,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DomainContract.UseCase.CreateArchiveFolder {
    override fun invoke(
        accountId: AccountId,
        folderName: String,
    ): Flow<Outcome<CreateArchiveFolderOutcome.Success, CreateArchiveFolderOutcome.Error>> = flow {
        if (folderName.isBlank()) {
            emit(Outcome.failure(CreateArchiveFolderOutcome.Error.InvalidFolderName(folderName = folderName)))
            return@flow
        }

        withContext(ioDispatcher) {
            accountManager.observeById(accountId).firstOrNull()
        } ?: run {
            emit(Outcome.failure(CreateArchiveFolderOutcome.Error.AccountNotFound))
            return@flow
        }

        val backendStorage = backendStorageFactory.createBackendStorage(accountId)
        val folderInfo = FolderInfo(
            serverId = folderName,
            name = folderName,
            type = LegacyFolderType.ARCHIVE,
        )

        try {
            val folderId = withContext(ioDispatcher) {
                backendStorage.updateFolders {
                    createFolder(folderInfo)
                }
            }

            if (folderId == null) {
                emit(
                    Outcome.failure(
                        CreateArchiveFolderOutcome.Error.LocalFolderCreationError(folderName = folderName),
                    ),
                )
            } else {
                emit(Outcome.success(CreateArchiveFolderOutcome.Success.LocalFolderCreated))
                val serverId = FolderServerId(folderInfo.serverId)
                emit(Outcome.success(CreateArchiveFolderOutcome.Success.SyncStarted(serverId = serverId)))
                val remoteFolderCreator = withContext(ioDispatcher) { remoteFolderCreatorFactory.create(accountId) }
                val outcome = remoteFolderCreator
                    .create(folderServerId = serverId, mustCreate = false, folderType = LegacyFolderType.ARCHIVE)
                when (outcome) {
                    is Outcome.Failure<RemoteFolderCreationOutcome.Error> -> emit(
                        Outcome.failure(
                            CreateArchiveFolderOutcome.Error.SyncError.Failed(
                                serverId = serverId,
                                message = outcome.error.toString(),
                                exception = null,
                            ),
                        ),
                    )

                    is Outcome.Success<RemoteFolderCreationOutcome.Success> -> handleRemoteFolderCreationSuccess(
                        localFolderId = folderId,
                        folderName = folderName,
                        accountId = accountId,
                        emit = ::emit,
                    )
                }
            }
        } catch (e: MessagingException) {
            emit(Outcome.failure(CreateArchiveFolderOutcome.Error.UnhandledError(throwable = e)))
        }
    }

    private suspend fun handleRemoteFolderCreationSuccess(
        localFolderId: FolderId,
        folderName: String,
        accountId: AccountId,
        emit: suspend (Outcome<CreateArchiveFolderOutcome.Success, CreateArchiveFolderOutcome.Error>) -> Unit,
    ) {
        val specialFolderUpdater = specialFolderUpdaterFactory.create(accountId)
        emit(Outcome.success(CreateArchiveFolderOutcome.Success.UpdatingSpecialFolders))
        withContext(ioDispatcher) {
            specialFolderUpdater.setSpecialFolder(
                type = FolderType.ARCHIVE,
                folderId = findFolderId(accountId, localFolderId, folderName),
                selection = SpecialFolderSelection.MANUAL,
            )
            // The special folder updater saves the account; saving the copy read earlier would undo that
            specialFolderUpdater.updateSpecialFolders()
        }
        emit(Outcome.success(CreateArchiveFolderOutcome.Success.Created))
    }

    /**
     * Providers that key folders by server id (Tuta, Proton) replace the name-keyed local placeholder with the real
     * folder when they refresh the folder list, so the placeholder id would leave the account without an Archive
     * folder. When the remote folder already exists it is a different row than the placeholder, so prefer a folder
     * carrying the requested name other than the placeholder, then the placeholder, then any folder with the name.
     */
    private suspend fun findFolderId(accountId: AccountId, localFolderId: FolderId, folderName: String): FolderId {
        val folders = when (val outcome = remoteFolderQueryRepository.getAllByAccountId(accountId)) {
            is Outcome.Success<List<RemoteFolder>> -> outcome.data
            is Outcome.Failure<*> -> return localFolderId
        }
        return folders.firstOrNull { it.name == folderName && it.id != localFolderId }?.id
            ?: folders.firstOrNull { it.id == localFolderId }?.id
            ?: folders.firstOrNull { it.name == folderName }?.id
            ?: localFolderId
    }
}
