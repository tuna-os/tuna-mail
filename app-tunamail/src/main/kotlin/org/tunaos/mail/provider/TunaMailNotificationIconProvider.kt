package org.tunaos.mail.provider

import net.thunderbird.core.android.common.provider.NotificationIconResourceProvider
import org.tunaos.mail.R

class TunaMailNotificationIconProvider : NotificationIconResourceProvider {
    override val pushNotificationIcon: Int
        get() = R.drawable.ic_logo_tunamail_white
}
