package com.artemchep.keyguard.android.autofillkeyboard

import com.artemchep.keyguard.di.VaultSessionScope
import org.koin.dsl.module
import org.koin.plugin.module.dsl.scoped
import org.koin.plugin.module.dsl.single

class AutofillKeyboardModule {
    val module = module {
        // The keyboard and its activity carry the field's context between
        // them, whether the vault is open or not.
        single<AutofillKeyboardCarriedContextStore>()
        scope<VaultSessionScope> {
            // The keyboard and its activity share the user's picks and
            // grants until the vault locks.
            scoped<AutofillKeyboardSelectionStore>()
        }
    }
}
