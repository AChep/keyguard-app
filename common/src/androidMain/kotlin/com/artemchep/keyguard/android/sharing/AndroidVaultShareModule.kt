package com.artemchep.keyguard.android.sharing

import com.artemchep.keyguard.common.service.browser.VaultShareForeground
import com.artemchep.keyguard.common.service.browser.VaultShareSessionManager
import com.artemchep.keyguard.di.VaultScopeSource
import com.artemchep.keyguard.di.VaultSessionScope
import org.koin.dsl.bind
import org.koin.dsl.module

class AndroidVaultShareModule {
    val module = module {
        single { AndroidVaultShareForeground(get()) } bind VaultShareForeground::class
        scope<VaultSessionScope> {
            scoped {
                VaultShareSessionManager(
                    vault = checkNotNull(getSource<VaultScopeSource>()).coroutineScope,
                    foreground = get(),
                )
            }
        }
    }
}
