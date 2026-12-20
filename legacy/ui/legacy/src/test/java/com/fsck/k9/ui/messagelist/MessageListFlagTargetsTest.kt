package com.fsck.k9.ui.messagelist

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.mail.message.MessageId
import net.thunderbird.feature.mail.message.MessageIdFactory
import org.junit.Test

class MessageListFlagTargetsTest {
    private val id7 = MessageIdFactory.create()
    private val id8 = MessageIdFactory.create()
    private val id9 = MessageIdFactory.create()

    @Test
    fun `filterByMessageReferences should find items by the reference a MessageItemUi carries`() {
        val tutaMessage = fixtureMessageListItem(messageUid = "O1qC-6--F-0", messageId = id7)
        val localMessage = fixtureMessageListItem(messageUid = "K9LOCAL:3", messageId = id8)
        val imapMessage = fixtureMessageListItem(messageUid = "42", messageId = id9)
        val items = listOf(tutaMessage, localMessage, imapMessage)

        val found = items.filterByMessageReferences(
            listOf(tutaMessage.messageReference.toIdentityString(), localMessage.messageReference.toIdentityString()),
        )

        assertThat(found).containsExactly(tutaMessage, localMessage)
    }

    @Test
    fun `toFlagTargets should flag message ids, not server UIDs`() {
        val items = listOf(
            fixtureMessageListItem(messageUid = "42", messageId = id7),
            fixtureMessageListItem(messageUid = "O1qC-6--F-0", messageId = id8),
        )

        val targets = items.toFlagTargets(showingThreadedList = false)

        assertThat(targets).isEqualTo(
            mapOf(FIXTURE_ACCOUNT_ID to flagTargets(messageIds = listOf(id7, id8))),
        )
    }

    @Test
    fun `toFlagTargets should flag a collapsed thread through its root only in a threaded list`() {
        val items = listOf(
            fixtureMessageListItem(messageId = id7, threadCount = 3, threadRoot = 5L),
            fixtureMessageListItem(messageId = id8, threadCount = 1, threadRoot = 8L),
        )

        assertThat(items.toFlagTargets(showingThreadedList = true)).isEqualTo(
            mapOf(FIXTURE_ACCOUNT_ID to flagTargets(messageIds = listOf(id8), threadRootIds = listOf(5L))),
        )
        assertThat(items.toFlagTargets(showingThreadedList = false)).isEqualTo(
            mapOf(FIXTURE_ACCOUNT_ID to flagTargets(messageIds = listOf(id7, id8))),
        )
    }

    @Test
    fun `toFlagTargets should group items by account`() {
        val otherAccountId = AccountIdFactory.of("0f5d4a3b-8f53-4f4a-9a3c-7d6f2b0a1e22")
        val otherAccount = fixtureLegacyAccount(id = otherAccountId)
        val items = listOf(
            fixtureMessageListItem(messageId = id7),
            fixtureMessageListItem(account = otherAccount, messageId = id8),
        )

        val targets = items.toFlagTargets(showingThreadedList = false)

        assertThat(targets).isEqualTo(
            mapOf(
                FIXTURE_ACCOUNT_ID to flagTargets(messageIds = listOf(id7)),
                otherAccountId to flagTargets(messageIds = listOf(id8)),
            ),
        )
    }

    private fun flagTargets(messageIds: List<MessageId>, threadRootIds: List<Long> = emptyList()) =
        MessageListFlagTargets(messageIds = messageIds, threadRootIds = threadRootIds)
}
