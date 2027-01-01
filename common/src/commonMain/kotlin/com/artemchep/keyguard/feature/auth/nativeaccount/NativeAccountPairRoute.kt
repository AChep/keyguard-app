package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingMethodActions
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope

/**
 * A pairing of a native account: this device adds the account [accountId], by its local id, to
 * another device (flow 1), or, with an [invitee], shows a code that invites that person into it
 * (flow 2); without an account it is added to one of its person's, or, [invited], reads an
 * invitation. Where a device is added either one shows the code: [mode] is what this one does.
 * With [helpsRecover] this device shows a code by which someone recovers with their
 * kit (flow 3); with a [kit] it reads one, to recover its person with that kit. A code of the
 * other purpose is refused. Offered only where a native account is,
 * see [com.artemchep.keyguard.feature.home.settings.accounts.model.addableAccountTypes].
 * [addScreenId] identifies the Add screen to close along with this one on a successful join.
 * The router preserves entry IDs across a vault lock, but replaces the navigation controller.
 *
 * @property invitee the name the host typed for the person this device invites: the pairing's
 * purpose is then an invitation. Only with an [accountId].
 * @property invited `true` where this device, with no [accountId], reads an invitation.
 * @property helpsRecover `true` where this device, with an [accountId], helps someone recover.
 * @property kit the code of a recovery kit the person typed, with no [accountId]. The route has
 * no descriptor, so the navigation saves nothing of it but its kind; the screen wipes the code
 * once it goes.
 * @property mode whether this device shows the code or reads the other one's. An invitation and a
 * recovery have one direction, the default one.
 * @property codeRelay where a device with no [accountId] shows its code. The screen forgets it
 * once it goes, as it does the [kit].
 */
data class NativeAccountPairRoute(
    val accountId: String?,
    val invitee: String? = null,
    val invited: Boolean = false,
    val helpsRecover: Boolean = false,
    val kit: NativeTypedKit? = null,
    val addScreenId: String? = null,
    val mode: PairingMode = defaultPairingMode(accountId),
    val codeRelay: NativeCodeRelay? = null,
) : Route {
    @Composable
    override fun Content() {
        NativeAccountPairScreen(
            accountId = accountId,
            invitee = invitee,
            invited = invited,
            helpsRecover = helpsRecover,
            kit = kit,
            addScreenId = addScreenId,
            mode = mode,
            codeRelay = codeRelay,
        )
    }
}

/** The device that has the account shows the code, unless its person chose otherwise. */
internal fun defaultPairingMode(accountId: String?): PairingMode =
    if (accountId != null) PairingMode.SHOW_CODE else PairingMode.SCAN_CODE

/** Adds a device to [accountId] with a code that this device, or the new one, shows; not while [isBusy]. */
internal fun RememberStateFlowScope.pairingCodeActions(
    accountId: String,
    isBusy: () -> Boolean = { false },
) = pairingMethodActions { scan ->
    val mode = if (scan) PairingMode.SCAN_CODE else PairingMode.SHOW_CODE
    if (!isBusy()) navigate(NavigationIntent.NavigateToRoute(NativeAccountPairRoute(accountId, mode = mode)))
}

/**
 * The code of a recovery kit as the person typed it, kept in memory only, for one pairing screen:
 * each attempt is handed a [copy], wiped once the pairing read it, and [wipe] clears it once the
 * screen goes. It is equal only to itself, and never shows its characters.
 */
class NativeTypedKit(chars: CharArray) {
    private val chars = chars.copyOf()

    /** A copy of the code, the caller's to wipe. */
    fun copy(): CharArray = chars.copyOf()

    internal var wiped = false
        private set

    fun wipe() {
        chars.fill('\u0000')
        wiped = true
    }

    override fun toString(): String = "NativeTypedKit([redacted])"
}

/**
 * The relay a new device shows its code at, as its person chose it on the Add screen, kept in
 * memory only, for one pairing screen: it may hold an access token, so [forget] drops it once
 * the screen goes. It is equal only to itself, and never shows what it holds.
 */
class NativeCodeRelay(network: P2pNetwork) {
    /** Null once the screen went. */
    internal var network: P2pNetwork? = network
        private set

    internal fun forget() {
        network = null
    }

    override fun toString(): String = "NativeCodeRelay([redacted])"
}
