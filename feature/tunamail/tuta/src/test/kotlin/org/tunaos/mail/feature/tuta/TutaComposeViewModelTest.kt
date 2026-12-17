package org.tunaos.mail.feature.tuta

import androidx.lifecycle.SavedStateHandle
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.tunaos.mail.backend.tuta.TUTA_CONFIDENTIAL_HEADER
import org.tunaos.tuta.ContactPassword

/**
 * What a composer still knows after the system ended the process and restored it: what the saved state holds, and
 * nothing that was in memory.
 */
class TutaComposeViewModelTest {
    private val savedState = SavedStateHandle()
    private val state = TutaComposeViewModel(savedState).state

    @Test
    fun `a restored composer still sends a message marked confidential as confidential`() {
        state.setConfidential(true)

        val restored = restored()

        assertThat(restored.isConfidential).isTrue()
        assertThat(restored.check(listOf(OUTSIDE))).isEqualTo(SendCheck.Lookup(listOf(OUTSIDE)))
        assertThat(restored.headers()).isEqualTo(mapOf(TUTA_CONFIDENTIAL_HEADER to "yes"))
    }

    @Test
    fun `a restored composer keeps the choice of the draft it had opened`() {
        state.onDraftOpened("yes")

        assertThat(restored().isConfidential).isTrue()
    }

    @Test
    fun `a restored composer keeps the user's choice over a draft opened after it`() {
        state.onDraftOpened("yes")
        state.setConfidential(false)

        val restored = restored()
        restored.onDraftOpened("yes")

        assertThat(restored.isConfidential).isFalse()
    }

    @Test
    fun `a restored composer that had no choice yet takes the draft's`() {
        val restored = restored()
        restored.onDraftOpened("yes")

        assertThat(restored.isConfidential).isTrue()
    }

    @Test
    fun `a restored composer keeps a choice that followed the message from another account`() {
        state.follow(TutaComposeState().apply { setConfidential(true) })

        val restored = restored()
        restored.onDraftOpened("no")

        assertThat(restored.isConfidential).isTrue()
    }

    @Test
    fun `the saved state holds the choice and no password, so a restored composer asks again`() {
        val contact = ContactPassword(address = OUTSIDE, external = true, password = "Stored-Pass-2")
        state.setConfidential(true)
        state.adopt(listOf(OUTSIDE), listOf(contact))
        state.setPassword(OUTSIDE, "Typed-Pass-1")
        state.confirm(listOf(OUTSIDE))
        assertThat(state.check(listOf(OUTSIDE))).isEqualTo(SendCheck.Ready)

        assertThat(saved()).isEqualTo(mapOf("confidential" to true, "chosen" to true))

        val restored = restored()
        restored.adopt(listOf(OUTSIDE), listOf(contact))
        assertThat(restored.check(listOf(OUTSIDE))).isEqualTo(SendCheck.AskPasswords(listOf(OUTSIDE)))
    }

    private fun saved(): Map<String, Any?> = savedState.keys().associateWith { savedState.get<Any?>(it) }

    /** The state of a composer made from what the saved state holds now, as after the end of the process. */
    private fun restored(): TutaComposeState = TutaComposeViewModel(SavedStateHandle(saved())).state

    private companion object {
        const val OUTSIDE = "ann@example.com"
    }
}
