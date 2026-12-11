package org.tunaos.mail.widget

import app.k9mail.feature.widget.message.list.MessageListWidgetConfig
import app.k9mail.feature.widget.unread.UnreadWidgetConfig
import net.thunderbird.feature.widget.message.list.featureWidgetMessageListModule
import org.koin.dsl.module

internal val widgetDiModule = module {
    includes(featureWidgetMessageListModule)

    single<MessageListWidgetConfig> { TunaMailMessageListWidgetConfig() }
    single<UnreadWidgetConfig> { TunaMailUnreadWidgetConfig() }
}
