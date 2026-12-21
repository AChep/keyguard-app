package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserEvent
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserMessages
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReply
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserVaultState
import com.artemchep.keyguard.feature.browserextension.protocol.VaultEvent
import com.artemchep.keyguard.feature.browserextension.protocol.VaultResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest

/**
 * The vault state this connection has reported, in writer order. Retain only
 * the unlock ID so queued events never keep an old vault alive.
 */
internal class BrowserVaultReports(
    private val vaultAccess: BrowserVaultAccess,
    private val isAuthorized: () -> Boolean,
    private val pairingError: suspend () -> BrowserError?,
) {
    private var reportedVaultId: String? = null

    private fun currentId(): String? = vaultAccess.currentKey()?.session?.id

    fun report(confirmed: String? = currentId()): BrowserVaultState = remember(confirmed?.takeIf { it == currentId() })

    fun unlockReply(confirmed: String?): BrowserReply {
        val id = currentId()
        // An unlock reply must not hide a replacement from the event collector.
        val unlocked = id == reportedVaultId || (reportedVaultId == null && id == confirmed)
        return browserOk(VaultResponse(vault = remember(id.takeIf { unlocked })))
    }

    private fun remember(id: String?): BrowserVaultState {
        reportedVaultId = id
        return if (id == null) BrowserVaultState.LOCKED else BrowserVaultState.UNLOCKED
    }

    /** Pushes the changes of the vault's state to an authorized session. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun push(
        runGrant: Flow<BrowserRunGrants.Grant?>,
        writer: BrowserSessionWriter,
    ) {
        runGrant
            .flatMapLatest { if (it != null) vaultAccess.sessionId else emptyFlow() }
            .collect { id ->
                // State flows may skip the locked interval between two unlocked sessions.
                // Invalidate the old session even if its lock was queued behind a busy writer.
                writer.send {
                    val current = currentId()
                    if (reportedVaultId != null && reportedVaultId != current && isAuthorized()) {
                        vaultEvent(null)
                    } else {
                        null
                    }
                }
                if (id == null || !isAuthorized() || pairingError() != null) return@collect
                writer.send {
                    if (reportedVaultId != id && currentId() == id && isAuthorized()) {
                        vaultEvent(id)
                    } else {
                        null
                    }
                }
            }
    }

    private fun vaultEvent(id: String?): ByteArray =
        BrowserMessages.event(BrowserEvent.VAULT, browserOk(VaultEvent(remember(id))).fields)
}
