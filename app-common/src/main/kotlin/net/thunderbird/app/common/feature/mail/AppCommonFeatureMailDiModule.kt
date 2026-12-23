package net.thunderbird.app.common.feature.mail

import com.fsck.k9.backend.BackendManager
import com.fsck.k9.backends.ImapBackendFactory
import com.fsck.k9.controller.MessagingController
import com.fsck.k9.mailstore.DefaultSpecialFolderUpdaterFactory
import net.thunderbird.app.common.feature.mail.message.mailMessageDiModule
import net.thunderbird.backend.api.folder.RemoteFolderCreator
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderListRefresher
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.backend.imap.DefaultImapRemoteFolderCreatorFactory
import net.thunderbird.backend.imap.ImapRemoteFolderCreatorFactory
import net.thunderbird.feature.mail.folder.api.SpecialFolderUpdater
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal val appCommonFeatureMailDiModule = module {

    includes(mailMessageDiModule)

    factory<SpecialFolderUpdater.Factory> {
        DefaultSpecialFolderUpdaterFactory(
            accountManager = get(),
            remoteFolderQueryRepository = get(),
            folderDetailsRepository = get(),
            specialFolderSelectionStrategy = get(),
            coroutineScope = get(named("AppCoroutineScope")),
            logger = get(),
        )
    }

    single<ImapRemoteFolderCreatorFactory> {
        DefaultImapRemoteFolderCreatorFactory(
            logger = get(),
            backendFactory = get<ImapBackendFactory>(),
        )
    }

    single<RemoteFolderCreator.Factory> {
        RemoteFolderCreatorResolver(
            accountManager = get(),
            imapFactory = get(),
            backendFolderCreator = { get<BackendManager>().getBackend(it) as? RemoteFolderCreator },
        )
    }

    single<RemoteFolderRenamer.Factory> {
        RemoteFolderRenamerResolver(
            accountManager = get(),
            backendFolderRenamer = { get<BackendManager>().getBackend(it) as? RemoteFolderRenamer },
        )
    }

    single<RemoteFolderDeleter.Factory> {
        RemoteFolderDeleterResolver(
            accountManager = get(),
            backendFolderDeleter = { get<BackendManager>().getBackend(it) as? RemoteFolderDeleter },
        )
    }

    single<RemoteFolderListRefresher> {
        QueuedRemoteFolderListRefresher(
            enqueueRefresh = { accountId, onFinished ->
                get<MessagingController>().refreshFolderList(accountId, onFinished)
            },
        )
    }
}
