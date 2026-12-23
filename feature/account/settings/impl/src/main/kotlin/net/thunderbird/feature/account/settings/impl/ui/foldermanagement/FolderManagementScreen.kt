package net.thunderbird.feature.account.settings.impl.ui.foldermanagement

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import net.thunderbird.components.ui.bolt.atom.button.ButtonIcon
import net.thunderbird.components.ui.bolt.atom.button.ButtonOutlined
import net.thunderbird.components.ui.bolt.atom.icon.Icons
import net.thunderbird.components.ui.bolt.atom.text.TextBodyMedium
import net.thunderbird.components.ui.bolt.atom.text.TextTitleMedium
import net.thunderbird.components.ui.bolt.atom.textfield.TextFieldOutlined
import net.thunderbird.components.ui.bolt.organism.AlertDialog
import net.thunderbird.components.ui.bolt.theme.BoltTheme
import net.thunderbird.core.ui.contract.mvi.observe
import net.thunderbird.core.ui.setting.Setting
import net.thunderbird.core.ui.setting.SettingDecoration
import net.thunderbird.core.ui.setting.SettingViewProvider
import net.thunderbird.core.ui.setting.component.list.item.SettingItemLayout
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.settings.R
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Effect
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Event
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.Message
import net.thunderbird.feature.account.settings.impl.ui.foldermanagement.FolderManagementContract.State
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter
import net.thunderbird.feature.mail.folder.api.RemoteFolder
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun FolderManagementScreen(
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: FolderManagementContract.ViewModel = koinViewModel<FolderManagementViewModel> {
        parametersOf(accountId)
    },
    provider: SettingViewProvider = koinInject(),
) {
    val (state, dispatch) = viewModel.observe { effect ->
        when (effect) {
            Effect.NavigateBack -> onBack()
        }
    }

    BackHandler(onBack = onBack)

    FolderManagementContent(
        state = state.value,
        onEvent = dispatch,
        provider = provider,
    )
}

@Composable
private fun FolderManagementContent(
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
) {
    var folderToRename by remember { mutableStateOf<RemoteFolder?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var folderToDelete by remember { mutableStateOf<RemoteFolder?>(null) }

    val subtitle = messageText(state.message, state.isLoading)
    val settings = folderSettings(
        state = state,
        onRename = { folder ->
            folderToRename = folder
            renameValue = folder.ownName(state.folderPathDelimiter)
        },
        onDelete = { folderToDelete = it },
    )

    provider.SettingView(
        title = stringResource(R.string.account_settings_manage_folders),
        subtitle = subtitle,
        settings = settings,
        onSettingValueChange = {},
        onBack = { onEvent(Event.OnBackPressed) },
        actions = {
            ButtonIcon(
                onClick = { onEvent(Event.Refresh) },
                imageVector = Icons.Outlined.Sync,
                contentDescription = stringResource(R.string.account_settings_folder_management_refresh),
            )
        },
    )

    folderToRename?.let { folder ->
        RenameFolderDialog(
            name = renameValue,
            onNameChange = { renameValue = it },
            onConfirm = {
                onEvent(Event.RenameFolder(folder, renameValue))
                folderToRename = null
            },
            onDismiss = { folderToRename = null },
        )
    }

    folderToDelete?.let { folder ->
        DeleteFolderDialog(
            folderName = folder.name,
            onConfirm = {
                onEvent(Event.DeleteFolder(folder))
                folderToDelete = null
            },
            onDismiss = { folderToDelete = null },
        )
    }
}

/** The last part of the folder's path. Without a delimiter the whole name is one part. */
private fun RemoteFolder.ownName(delimiter: FolderPathDelimiter): String =
    if (delimiter.isEmpty()) name else name.substringAfterLast(delimiter)

@Composable
private fun messageText(
    message: Message?,
    isLoading: Boolean,
): String? = when (message) {
    Message.Working -> stringResource(R.string.account_settings_folder_management_working)

    Message.Done -> stringResource(R.string.account_settings_folder_management_done)

    Message.NotFound -> stringResource(R.string.account_settings_folder_management_not_found)

    is Message.Rejected -> stringResource(R.string.account_settings_folder_management_rejected, message.reason)

    is Message.Failed -> stringResource(R.string.account_settings_folder_management_failed, message.reason)

    Message.LoadFailed -> stringResource(R.string.account_settings_folder_management_load_failed)

    is Message.RefreshFailed ->
        stringResource(R.string.account_settings_folder_management_refresh_failed, message.reason)

    Message.OperationUnavailable -> stringResource(R.string.account_settings_folder_management_unavailable)

    null -> if (isLoading) stringResource(R.string.account_settings_folder_management_loading) else null
}

/** Whether the shown folders may be incomplete, so that none shown doesn't mean the account has none. */
private fun Message?.isLoadError(): Boolean = this == Message.LoadFailed || this is Message.RefreshFailed

private fun folderSettings(
    state: State,
    onRename: (RemoteFolder) -> Unit,
    onDelete: (RemoteFolder) -> Unit,
): ImmutableList<Setting> = buildList {
    if (state.isUnsupported) {
        add(
            textItem(
                id = "folder_management_unavailable",
                textResId = R.string.account_settings_folder_management_unavailable,
            ),
        )
    }
    if (state.folders.isEmpty() && !state.isLoading && !state.message.isLoadError()) {
        add(textItem(id = "folder_management_empty", textResId = R.string.account_settings_folder_management_empty))
    }
    state.folders.forEach { folder ->
        add(
            SettingDecoration.Custom(id = "folder_management_${folder.id}") { modifier ->
                FolderManagementItem(
                    folder = folder,
                    canRename =
                    state.canRename && !state.isChanging && folder.serverId in state.renameableFolderServerIds,
                    canDelete =
                    state.canDelete && !state.isChanging && folder.serverId in state.deletableFolderServerIds,
                    onRename = { onRename(folder) },
                    onDelete = { onDelete(folder) },
                    modifier = modifier,
                )
            },
        )
    }
}.toImmutableList()

private fun textItem(id: String, @StringRes textResId: Int): Setting = SettingDecoration.Custom(id = id) { modifier ->
    TextBodyMedium(
        text = stringResource(textResId),
        modifier = modifier.padding(horizontal = BoltTheme.spacings.double, vertical = BoltTheme.spacings.oneHalf),
    )
}

@Composable
private fun RenameFolderDialog(
    name: String,
    onNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        title = stringResource(R.string.account_settings_folder_management_rename),
        confirmText = stringResource(R.string.account_settings_folder_management_save),
        dismissText = stringResource(R.string.account_settings_cancel_action),
        confirmButtonEnabled = name.isNotBlank(),
        onConfirmClick = onConfirm,
        onDismissClick = onDismiss,
        onDismissRequest = onDismiss,
    ) {
        TextFieldOutlined(
            value = name,
            onValueChange = onNameChange,
            label = stringResource(R.string.account_settings_folder_management_name),
            isRequired = true,
        )
    }
}

@Composable
private fun DeleteFolderDialog(
    folderName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        title = stringResource(R.string.account_settings_folder_management_delete),
        text = stringResource(R.string.account_settings_folder_management_delete_confirmation, folderName),
        confirmText = stringResource(R.string.account_settings_folder_management_delete),
        dismissText = stringResource(R.string.account_settings_cancel_action),
        onConfirmClick = onConfirm,
        onDismissClick = onDismiss,
        onDismissRequest = onDismiss,
    )
}

@Composable
private fun FolderManagementItem(
    folder: RemoteFolder,
    canRename: Boolean,
    canDelete: Boolean,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingItemLayout(
        onClick = null,
        icon = Icons.Outlined.Folder,
        modifier = modifier,
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BoltTheme.spacings.half),
            ) {
                if (canRename) {
                    ButtonOutlined(
                        text = stringResource(R.string.account_settings_folder_management_rename),
                        onClick = onRename,
                    )
                }
                if (canDelete) {
                    ButtonIcon(
                        onClick = onDelete,
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.account_settings_folder_management_delete),
                    )
                }
            }
        },
    ) {
        TextTitleMedium(text = folder.name, modifier = Modifier.fillMaxWidth())
    }
}
