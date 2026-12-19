package org.tunaos.mail.backend.proton

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import com.fsck.k9.mail.AuthenticationFailedException
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import org.tunaos.mail.backend.session.TunaSessionSource
import org.tunaos.proton.ProtonClient
import org.tunaos.proton.ProtonException
import org.tunaos.proton.ProtonTransport

class StoredSessionProtonApiTest {
    private var stored: String? = null
    private val requests = mutableListOf<String>()
    private val replies = ArrayDeque<String>()
    private val client = ProtonClient(
        transport = ProtonTransport { request ->
            requests += request
            replies.removeFirst()
        },
    )
    private val sessions = object : TunaSessionSource {
        override fun current() = stored

        override fun save(session: String) {
            stored = session
        }

        override fun invalidate() {
            stored = null
        }
    }
    private val api = StoredSessionProtonApi(sessions = sessions, client = client)

    @Test
    fun `without a stored session every call is an authentication failure`() = runTest {
        assertFailure { api.sync(limit = 1, folder = "0") }.isInstanceOf<AuthenticationFailedException>()
        assertThat(requests).isEmpty()
    }

    @Test
    fun `a session the reply rotates is saved`() = runTest {
        stored = session("old")
        replies += syncReply(session("new"))

        api.sync(limit = 1, folder = "0")

        assertThat(stored).isEqualTo(session("new"))
        assertThat(requests.single()).contains(""""access_token":"old"""")
    }

    @Test
    fun `a refused session is dropped so a new sign-in is picked up`() = runTest {
        stored = session("revoked")
        replies += """{"version":1,"error":{"code":"session_revoked"}}"""
        assertFailure { api.sync(limit = 1, folder = "0") }.isInstanceOf<ProtonException.Session>()

        stored = session("fresh")
        replies += syncReply(session("fresh"))
        api.sync(limit = 1, folder = "0")

        assertThat(requests.last()).contains(""""access_token":"fresh"""")
    }

    @Test
    fun `a session Proton refused for good is forgotten`() = runTest {
        for (code in listOf("session_revoked", "session_invalid")) {
            stored = session("dead")
            replies += """{"version":1,"error":{"code":"$code"}}"""

            assertFailure { api.sync(limit = 1, folder = "0") }.isInstanceOf<ProtonException.Session>()

            assertThat(stored).isNull()
        }
    }

    @Test
    fun `a failed revoke does not forget the session`() = runTest {
        stored = session("kept")
        replies += """{"version":1,"error":{"code":"revoke_failed"}}"""

        assertFailure { api.sync(limit = 1, folder = "0") }.isInstanceOf<ProtonException.Session>()

        assertThat(stored).isEqualTo(session("kept"))
    }

    private fun session(token: String) = """{"login":"a@proton.me","access_token":"$token"}"""

    private fun syncReply(session: String) =
        """{"version":1,"result":{"folders":[],"folder":"0","messages":[],"exists":0,"offset":0,""" +
            """"event_id":"e1","session":$session}}"""
}
