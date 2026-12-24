package com.artemchep.keyguard.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.content.pm.ShortcutManagerCompat
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.LocalAppMode
import com.artemchep.keyguard.android.sharing.AndroidVaultShareForeground
import com.artemchep.keyguard.android.util.ShortcutIds
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import com.artemchep.keyguard.feature.keyguard.AppRoute
import com.artemchep.keyguard.feature.navigation.NavigationNode
import com.artemchep.keyguard.platform.recordLog

class MainActivity : BaseActivity() {
    companion object {
        fun getIntent(
            context: Context,
        ): Intent = Intent(context, MainActivity::class.java)
    }

    private val deeplinkService by lazy { koin.get<DeeplinkService>() }

    @Composable
    override fun Content() {
        Column {
            CompositionLocalProvider(
                LocalAppMode provides AppMode.Main,
            ) {
                NavigationNode(
                    id = "App:Main",
                    route = AppRoute,
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recordLog("Opened main activity")
        updateDeeplinkFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        updateDeeplinkFromIntent(intent)
    }

    private fun updateDeeplinkFromIntent(intent: Intent) {
        if (intent.hasExtra(DeeplinkService.VAULT_SHARE)) {
            koin.getOrNull<AndroidVaultShareForeground>()?.lookup(intent)?.let { request ->
                deeplinkService.put(DeeplinkService.VAULT_SHARE, request.id)
            }
        }
        val customFilter = intent.getStringExtra("customFilter")
        if (customFilter != null) {
            ShortcutManagerCompat.reportShortcutUsed(
                this,
                ShortcutIds.forFilter(customFilter),
            )
            deeplinkService.put(DeeplinkService.CUSTOM_FILTER, customFilter)
        }

        val customHome = intent.getStringExtra("customHome")
        if (customHome != null) {
            deeplinkService.put(DeeplinkService.CUSTOM_HOME, customHome)
        }

        val dta = intent.data
        if (dta != null) {
            when {
                dta.scheme in setOf("bitwarden", "keyguard") &&
                    dta.host == "webauthn-callback" && dta.path.isNullOrEmpty() &&
                    dta.userInfo == null && dta.port == -1 -> {
                    val data = dta.getQueryParameter("data")
                    deeplinkService.put("webauthn-callback", data)
                    deeplinkService.put("webauthn-error", dta.getQueryParameter("error"))
                }
            }
        }
    }
}
