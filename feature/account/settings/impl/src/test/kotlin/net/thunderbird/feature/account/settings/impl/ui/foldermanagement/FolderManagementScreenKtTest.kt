package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.k9mail.core.ui.compose.testing.BaseFakeViewModel
import app.k9mail.core.ui.compose.testing.ComposeTest
import app.k9mail.core.ui.compose.testing.onAllNodesWithContentDescription
import app.k9mail.core.ui.compose.testing.onAllNodesWithText
import app.k9mail.core.ui.compose.testing.onNodeWithContentDescription
import app.k9mail.core.ui.compose.testing.onNodeWithText
import app.k9mail.core.ui.compose.testing.setContentWithTheme
import assertk.assertThat
import assertk.assertions.containsExactly
import kotlin.test.Test
import net.thunderbird.components.ui.bolt.atom.text.TextBodyMedium
import net.thunderbird.core.ui.setting.SettingDecoration
import net.thunderbird.core.ui.setting.SettingValue
import net.thunderbird.core.ui.setting.SettingViewProvider
import net.thunderbird.core.ui.setting.Settings
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.account.settings.R
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Effect
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Event
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Message
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.State
import net.thunderbird.feature.mail.folder.FolderIdFactory
import net.thunderbird.feature.mail.folder.FolderType
import net.thunderbird.feature.mail.folder.api.RemoteFolder

internal class FolderManagementScreenKtTest : ComposeTest() {

    @Test
    fun `should offer rename and delete for a regular folder`() {
        setScreen(supportedState(remoteFolder("Work")))

        onAllNodesWithText(getString(R.string.account_settings_folder_management_rename)).assertCountEquals(1)
        onAllNodesWithContentDescription(getString(R.string.account_settings_folder_management_delete))
            .assertCountEquals(1)
    }

    @Test
    fun `should not offer rename or delete for system folders`() {
        val systemFolders = FolderType.entries
            .filterNot { it == FolderType.REGULAR }
            .map { remoteFolder(name = it.name, type = it) }

        setScreen(supportedState(*systemFolders.toTypedArray()))

        onNodeWithText("INBOX").assertExists()
        onAllNodesWithText(getString(R.string.account_settings_folder_management_rename)).assertCountEquals(0)
        onAllNodesWithContentDescription(getString(R.string.account_settings_folder_management_delete))
            .assertCountEquals(0)
    }

    @Test
    fun `should not offer rename or delete for a regular folder the backend says is not changeable`() {
        val folder = remoteFolder("Starred")
        val state = supportedState(folder).copy(
            renameableFolderServerIds = emptySet(),
            deletableFolderServerIds = emptySet(),
        )
        setScreen(state)

        onAllNodesWithText(getString(R.string.account_settings_folder_management_rename)).assertCountEquals(0)
        onAllNodesWithContentDescription(getString(R.string.account_settings_folder_management_delete))
            .assertCountEquals(0)
    }

    @Test
    fun `should show working status and hide actions while a folder change is in progress`() {
        setScreen(supportedState(remoteFolder("Work")).copy(isChanging = true, message = Message.Working))

        onNodeWithText(R.string.account_settings_folder_management_working).assertIsDisplayed()
        onAllNodesWithText(getString(R.string.account_settings_folder_management_rename)).assertCountEquals(0)
        onAllNodesWithContentDescription(getString(R.string.account_settings_folder_management_delete))
            .assertCountEquals(0)
    }

    @Test
    fun `rename dialog for a nested folder should edit only its own name`() {
        val folder = remoteFolder("Work/Projects")
        val viewModel = setScreen(supportedState(folder))

        onNodeWithText(R.string.account_settings_folder_management_rename).performClick()
        onNodeWithText("Projects").assertIsDisplayed()
        composeTestRule.onNode(hasSetTextAction()).performTextReplacement("Clients")
        onNodeWithText(R.string.account_settings_folder_management_save).performClick()

        assertThat(viewModel.events).containsExactly(Event.RenameFolder(folder, "Clients"))
    }

    @Test
    fun `rename dialog should split the path at the server's own delimiter`() {
        val folder = remoteFolder("Work.A/B")
        setScreen(supportedState(folder).copy(folderPathDelimiter = "."))

        onNodeWithText(R.string.account_settings_folder_management_rename).performClick()

        composeTestRule.onNode(hasSetTextAction()).assertTextContains("A/B")
    }

    @Test
    fun `rename dialog should show the whole name when folders have no hierarchy`() {
        val folder = remoteFolder("Work/Projects")
        setScreen(supportedState(folder).copy(folderPathDelimiter = ""))

        onNodeWithText(R.string.account_settings_folder_management_rename).performClick()

        composeTestRule.onNode(hasSetTextAction()).assertTextContains("Work/Projects")
    }

    @Test
    fun `delete dialog should say that subfolders are deleted too`() {
        setScreen(supportedState(remoteFolder("Work")))

        onNodeWithContentDescription(getString(R.string.account_settings_folder_management_delete)).performClick()

        onNodeWithText("Delete \"Work\" and all of its subfolders?").assertIsDisplayed()
    }

    @Test
    fun `should explain that folder management is unavailable for an unsupported account`() {
        setScreen(State(isLoading = false, folders = listOf(remoteFolder("Work")), isUnsupported = true))

        onNodeWithText(R.string.account_settings_folder_management_unavailable).assertIsDisplayed()
    }

    @Test
    fun `failed refresh should be shown and not claim that there are no folders`() {
        setScreen(supportedState().copy(message = Message.RefreshFailed("offline")))

        onNodeWithText("Couldn't refresh folders: offline").assertIsDisplayed()
        onAllNodesWithText(getString(R.string.account_settings_folder_management_empty)).assertCountEquals(0)
    }

    private fun setScreen(state: State): FakeFolderManagementViewModel {
        val viewModel = FakeFolderManagementViewModel(state)
        setContentWithTheme {
            FolderManagementScreen(
                accountId = AccountIdFactory.create(),
                onBack = {},
                viewModel = viewModel,
                provider = RenderingSettingViewProvider(),
            )
        }
        return viewModel
    }

    private fun supportedState(vararg folders: RemoteFolder) = State(
        isLoading = false,
        folders = folders.toList(),
        canRename = true,
        canDelete = true,
        renameableFolderServerIds = folders.filter {
            it.type == FolderType.REGULAR
        }.mapTo(mutableSetOf()) { it.serverId },
        deletableFolderServerIds = folders.filter {
            it.type == FolderType.REGULAR
        }.mapTo(mutableSetOf()) { it.serverId },
    )

    private fun remoteFolder(name: String, type: FolderType = FolderType.REGULAR) = RemoteFolder(
        id = FolderIdFactory.create(),
        serverId = "server-id-of-$name",
        name = name,
        type = type,
    )
}

private class FakeFolderManagementViewModel(
    initialState: State,
) : BaseFakeViewModel<State, Event, Effect>(initialState), FolderManagementContract.ViewModel

private class RenderingSettingViewProvider : SettingViewProvider {
    @Composable
    override fun SettingView(
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
        subtitle: String?,
        actions: @Composable (RowScope.() -> Unit),
    ) {
        Column(modifier = modifier) {
            subtitle?.let { TextBodyMedium(text = it) }
            settings.filterIsInstance<SettingDecoration.Custom>().forEach { it.customUi(Modifier) }
        }
    }
}
