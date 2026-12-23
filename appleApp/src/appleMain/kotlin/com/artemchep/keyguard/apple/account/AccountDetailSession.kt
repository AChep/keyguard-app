package com.artemchep.keyguard.apple.account

import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.GoogleDriveSettingsSnapshot
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.RemoteSettingsSheets
import com.artemchep.keyguard.apple.core.S3SettingsSnapshot
import com.artemchep.keyguard.apple.core.WebDavSettingsSnapshot
import com.artemchep.keyguard.apple.model.invokeAction
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import kotlinx.coroutines.CoroutineScope
import org.koin.core.scope.Scope

/** One presentation's account producer and actions. Methods and callbacks are main-confined. */
class AccountDetailSession internal constructor(
    val settingsSheets: RemoteSettingsSheets? = null,
    private val subscribe: (
        publish: (AccountDetailSnapshot, Map<String, () -> Unit>) -> Unit,
        owner: AccountDetailSession,
    ) -> KeyguardCancellable,
) {
    private val session = DetailSession<AccountDetailSnapshot, Map<String, () -> Unit>>(
        onDispose = { settingsSheets?.cancel() },
    )
    private var webDav: (WebDavSettingsSnapshot?) -> Unit = {}
    private var s3: (S3SettingsSnapshot?) -> Unit = {}
    private var drive: (GoogleDriveSettingsSnapshot?) -> Unit = {}

    fun observe(
        onWebDavChange: (WebDavSettingsSnapshot?) -> Unit = {},
        onS3Change: (S3SettingsSnapshot?) -> Unit = {},
        onGoogleDriveChange: (GoogleDriveSettingsSnapshot?) -> Unit = {},
        onChange: (AccountDetailSnapshot) -> Unit,
    ): KeyguardCancellable {
        webDav = session.gated(onWebDavChange)
        s3 = session.gated(onS3Change)
        drive = session.gated(onGoogleDriveChange)
        return session.observe(onChange) { publish -> subscribe(publish, this) }
    }

    internal fun interceptor(
        scope: CoroutineScope,
        koin: Scope,
        next: (NavigationIntent) -> Boolean,
    ): (NavigationIntent) -> Boolean = { intent ->
        settingsSheets?.intercept(intent, scope, koin, webDav, s3, drive) == true || next(intent)
    }

    fun invokeAction(id: String) = session.withActions { it.invokeAction(id) }

    fun close() = session.close()
}
