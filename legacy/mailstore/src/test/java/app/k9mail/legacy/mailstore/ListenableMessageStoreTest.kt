package app.k9mail.legacy.mailstore

import assertk.assertThat
import assertk.assertions.containsExactly
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListenableMessageStoreTest {
    private val events = mutableListOf<String>()

    @Test
    fun `changing a folder's server ID should notify listeners after the change`() {
        val testSubject = ListenableMessageStore(
            messageStore = createFakeMessageStore(),
            mainImmediateDispatcher = UnconfinedTestDispatcher(),
        )
        testSubject.addFolderSettingsChangedListener { events += "folder settings changed" }

        testSubject.changeFolderServerId("Work.Old", "Work.New", "Work.New")

        assertThat(events).containsExactly(
            "changeFolderServerId(Work.Old, Work.New, Work.New)",
            "folder settings changed",
        )
    }

    /** Records the calls. [MessageStore] has too many methods to implement here. */
    private fun createFakeMessageStore(): MessageStore = Proxy.newProxyInstance(
        MessageStore::class.java.classLoader,
        arrayOf(MessageStore::class.java),
    ) { _, method, arguments ->
        events += "${method.name}(${arguments.joinToString()})"
        null
    } as MessageStore
}
