package org.tunaos.mail

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEmpty
import kotlin.test.Test
import net.thunderbird.core.android.testing.RobolectricTest

class ExportedProvidersTest : RobolectricTest() {
    @Test
    fun `no content provider is open to other apps`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val providers = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
            .providers
            .orEmpty()

        assertThat(providers.filter { it.exported }.map { it.name }).isEmpty()
    }
}
