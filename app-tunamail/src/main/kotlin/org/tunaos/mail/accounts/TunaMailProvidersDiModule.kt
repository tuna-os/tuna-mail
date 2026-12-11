package org.tunaos.mail.accounts

import com.fsck.k9.backend.BackendManager
import org.koin.dsl.module
import org.tunaos.mail.feature.proton.featureTunaMailProtonDiModule
import org.tunaos.mail.feature.tuta.featureTunaMailTutaDiModule
import org.tunaos.mail.provider.TunaBackendReset
import org.tunaos.mail.provider.tunaMailProviderDiModule

/**
 * Tuna Mail's native accounts: the provider-neutral wiring and one module per provider. The backends and the address
 * discovery reach the app through `developmentModuleAdditions` (`tunaBackendFactories`, `tunaAutoDiscoveries`).
 */
internal val tunaMailProvidersDiModule = module {
    includes(tunaMailProviderDiModule)
    includes(featureTunaMailProtonDiModule)
    includes(featureTunaMailTutaDiModule)

    // An account that signed in again drops its open backend, so the next use (and push) runs on the new session.
    single { TunaBackendReset(get<BackendManager>()::removeBackend) }
}
