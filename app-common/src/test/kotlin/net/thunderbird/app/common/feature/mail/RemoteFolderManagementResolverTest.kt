package net.thunderbird.app.common.feature.mail

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.thunderbird.backend.api.folder.RemoteFolderChangeOutcome
import net.thunderbird.backend.api.folder.RemoteFolderDeleter
import net.thunderbird.backend.api.folder.RemoteFolderRenamer
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.android.account.fake.FakeLegacyAccountManager

class RemoteFolderManagementResolverTest {
    private val accountManager = FakeLegacyAccountManager()

    @Test
    fun `resolvers return backend capabilities when implemented`() = runTest {
        val account = accountOfType("native")
        val renamer = object : RemoteFolderRenamer {
            override suspend fun rename(folderServerId: String, newName: String) =
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
        }
        val deleter = object : RemoteFolderDeleter {
            override suspend fun delete(folderServerId: String) =
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
        }
        val renamerResolver = RemoteFolderRenamerResolver(accountManager) { renamer }
        val deleterResolver = RemoteFolderDeleterResolver(accountManager) { deleter }

        assertThat(renamerResolver.create(account.id)).isSameInstanceAs(renamer)
        assertThat(deleterResolver.create(account.id)).isSameInstanceAs(deleter)
    }

    @Test
    fun `one backend can provide both capabilities`() = runTest {
        val account = accountOfType("native")
        val backend = object : RemoteFolderRenamer, RemoteFolderDeleter {
            override suspend fun rename(folderServerId: String, newName: String) =
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)

            override suspend fun delete(folderServerId: String) =
                Outcome.success(RemoteFolderChangeOutcome.Success.Done)
        }

        val renamer = RemoteFolderRenamerResolver(accountManager) { backend }.create(account.id)
        val deleter = RemoteFolderDeleterResolver(accountManager) { backend }.create(account.id)

        assertThat(renamer.isRenameSupported).isTrue()
        assertThat(deleter.isDeleteSupported).isTrue()
    }

    @Test
    fun `resolvers return no-op capabilities when backend lacks support`() = runTest {
        val account = accountOfType("native")
        val renamerResolver = RemoteFolderRenamerResolver(accountManager) { null }
        val deleterResolver = RemoteFolderDeleterResolver(accountManager) { null }

        val renamer = renamerResolver.create(account.id)
        val deleter = deleterResolver.create(account.id)

        assertThat(renamer).isSameInstanceAs(NoOpRemoteFolderRenamer)
        assertThat(renamer.isRenameSupported).isFalse()
        assertThat(deleter).isSameInstanceAs(NoOpRemoteFolderDeleter)
        assertThat(deleter.isDeleteSupported).isFalse()
    }

    private fun accountOfType(type: String) = FakeData.legacyAccount.copy(
        incomingServerSettings = FakeData.legacyAccount.incomingServerSettings.copy(type = type),
    ).also { accountManager.createSync(it) }
}
