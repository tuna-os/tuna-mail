package net.thunderbird.core.ui.setting.dialog.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import app.k9mail.core.ui.compose.testing.ComposeTest
import app.k9mail.core.ui.compose.testing.onNodeWithContentDescription
import app.k9mail.core.ui.compose.testing.setContentWithTheme
import kotlin.test.Test
import net.thunderbird.components.ui.bolt.atom.button.ButtonIcon
import net.thunderbird.components.ui.bolt.atom.icon.Icons

internal class SettingTopBarTest : ComposeTest() {

    @Test
    fun `actions are shown when subtitle is absent`() {
        setContentWithTheme {
            SettingTopBar(
                title = "Manage folders",
                subtitle = null,
                onBack = {},
                actions = {
                    ButtonIcon(
                        onClick = {},
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = "Refresh",
                    )
                },
            )
        }

        onNodeWithContentDescription("Refresh").assertIsDisplayed()
    }
}
