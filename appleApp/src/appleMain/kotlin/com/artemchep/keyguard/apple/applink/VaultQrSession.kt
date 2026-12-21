package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.feature.qr.AuthenticatorRow
import com.artemchep.keyguard.feature.qr.AuthenticatorView
import com.artemchep.keyguard.feature.qr.VaultQrCapabilities
import com.artemchep.keyguard.feature.qr.VaultQrScan
import com.artemchep.keyguard.feature.qr.scanAuthenticator

class VaultQrScanner(webSharing: Boolean) {
    // iOS recognizes a passkey code and directs the user to the system Camera.
    private val capabilities = VaultQrCapabilities(webSharing, passkeys = true)
    val actions = capabilities.actions.map { it.name }

    fun read(
        text: String,
        live: Boolean,
    ) = VaultQrResult(VaultQrScan.read(text, live, capabilities))
}

class VaultQrResult internal constructor(internal val scan: VaultQrScan) {
    val kind = scan.action.name

    fun take(): String? = scan.take()
}

class VaultAuthenticatorRow internal constructor(
    val index: Int,
    row: AuthenticatorRow,
) {
    val title = row.title
    val detail = row.detail
    val suggested = row.suggested
    val create = row.create
    val replaces = row.replaces
    val reprompt = row.reprompt
}

class VaultAuthenticatorSnapshot internal constructor(
    val revision: Int,
    view: AuthenticatorView,
) {
    val step = view.step.name
    val title = view.title
    val detail = view.detail
    val partial = view.partial
    val rows = view.rows.mapIndexed(::VaultAuthenticatorRow)
}

class VaultAuthenticatorSession internal constructor(
    private val context: CoreContext,
    private val result: VaultQrResult,
    private val fallback: String,
) {
    private class Actions(
        val revision: Int,
        val view: AuthenticatorView,
    )

    private val session = DetailSession<VaultAuthenticatorSnapshot, Actions>()

    fun observe(
        onChange: (VaultAuthenticatorSnapshot) -> Unit,
        onClose: () -> Unit,
    ): KeyguardCancellable = session.observe(onChange, onClose) { publish, finish ->
        context.launchSessionObserver(onLocked = finish) { vault ->
            val owner = vault.sessionKoin.scanAuthenticator(this, result.scan, fallback)
            var revision = 0
            owner.state.collectOnMain { view ->
                revision++
                publish(VaultAuthenticatorSnapshot(revision, view), Actions(revision, view))
            }
        }
    }

    fun submit(
        revision: Int,
        index: Int,
        password: String,
    ) = session.withActions {
        if (it.revision == revision) it.view.submit(index, password)
    }

    fun close() = session.close()
}
