package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

/**
 * A pairing of a native account: this device shows a code for the account
 * [accountId], by its local id, which adds the account to another device (flow 1), or, with an
 * [invitee], invites that person into it (flow 2); without an account it reads a code of the
 * purpose its person chose: an account of theirs to add to this device, or, [invited], an
 * invitation. With [helpsRecover] this device shows a code by which someone recovers with their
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
 */
data class NativeAccountPairRoute(
    val accountId: String?,
    val invitee: String? = null,
    val invited: Boolean = false,
    val helpsRecover: Boolean = false,
    val kit: NativeTypedKit? = null,
    val addScreenId: String? = null,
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
        )
    }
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
