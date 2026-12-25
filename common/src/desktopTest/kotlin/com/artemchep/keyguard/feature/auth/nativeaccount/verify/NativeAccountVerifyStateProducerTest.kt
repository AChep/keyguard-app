package com.artemchep.keyguard.feature.auth.nativeaccount.verify

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.fingerprints
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprint
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds

/**
 * The fingerprint screen of a native account: the account's digits, the same for a
 * guest as for the host, and the digits copied and shown in large type.
 */
class NativeAccountVerifyStateProducerTest {
    @Test
    fun `the screen shows the fingerprint, copies its digits and shows them in large type`() = runBlocking {
        val a = firstDevice("A")
        val fingerprint = assertNotNull(a.fingerprint())
        withScreen { screen ->
            val state = screen.verify(a.fingerprints().fingerprint(a.accountId))
            assertEquals(fingerprint.groups, state.groups)
            // Only a phone also locks the app while it shows them.
            assertEquals(
                listOfNotNull(
                    "native.fingerprint.copy",
                    "largeType.show",
                    "largeType.showAndLock".takeIf { CurrentPlatform is Platform.Mobile },
                ),
                state.actions.map { it.id },
            )

            val digits = fingerprint.groups.joinToString(" ")
            val copy = state.actions.single { it.id == "native.fingerprint.copy" }
            assertEquals(TextHolder.Value(digits), copy.text)
            assertNotNull(copy.onClick).invoke()
            assertEquals(listOf(digits), screen.copied.toList())

            // A group a phrase.
            assertNotNull(state.actions.single { it.id == "largeType.show" }.onClick).invoke()
            val route = assertIs<LargeTypeRoute>(screen.routes.single())
            assertEquals(fingerprint.groups, route.args.phrases)
        }
    }

    @Test
    fun `a guest's screen shows the host's digits`() = runBlocking {
        val share = smallShare()
        withScreen { screen ->
            val host = screen.verify(share.host.fingerprints().fingerprint(share.host.accountId))
            val guest = screen.verify(share.ann.fingerprints().fingerprint(share.ann.accountId))
            assertEquals(host.groups, guest.groups)
        }
    }

    @Test
    fun `no fingerprint yet, the screen loads`() = runBlocking {
        withScreen { screen ->
            val state = withTimeout(30.seconds) {
                screen.create().nativeAccountVerifyStateProducer(flowOf(null)).first()
            }
            assertEquals(Loadable.Loading, state)
        }
    }

    private suspend fun SyncDevice.fingerprint(): NativeVaultFingerprint? =
        withTimeout(30.seconds) { fingerprints().fingerprint(accountId).first() }

    private suspend fun NativeFakeScreen.verify(
        fingerprintFlow: Flow<NativeVaultFingerprint?>,
    ): NativeAccountVerifyState = withTimeout(30.seconds) {
        create()
            .nativeAccountVerifyStateProducer(fingerprintFlow)
            .mapNotNull { (it as? Loadable.Ok)?.value }
            .first()
    }

    private suspend fun withScreen(block: suspend (NativeFakeScreen) -> Unit) {
        val screen = NativeFakeScreen()
        try {
            block(screen)
            assertEquals(emptyList(), screen.errors.toList())
            assertEquals(emptyList(), screen.messages.toList())
        } finally {
            screen.scope.cancel()
        }
    }
}
