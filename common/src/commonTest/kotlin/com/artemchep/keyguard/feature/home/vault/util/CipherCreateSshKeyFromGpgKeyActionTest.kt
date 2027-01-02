package com.artemchep.keyguard.feature.home.vault.util

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.KeyParameterRawZero
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.crypto.GpgSshKey
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddRouteImpl
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.test.TestKeyPairGenerator
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.fakeSshKeyPair
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CipherCreateSshKeyFromGpgKeyActionTest {
    @Test
    fun `a single key is copied after a confirmation without a choice`() = runTest {
        val screen = Screen(this)
        screen.click(listOf(SUBKEY))

        assertTrue(screen.openedDialog().items.isEmpty())
        screen.answer(ConfirmationResult.Confirm(emptyMap()))

        val args = screen.openedEditor()
        assertEquals(DSecret.Type.SshKey, args.type)
        assertEquals("Work", args.name)
        assertEquals(SUBKEY.fingerprint, args.keyPair?.publicKey?.fingerprint)
    }

    @Test
    fun `the chosen key is copied`() = runTest {
        val screen = Screen(this)
        screen.click(listOf(SUBKEY, PRIMARY))

        val item = assertIs<ConfirmationRoute.Args.Item.EnumItem>(screen.openedDialog().items.single())
        assertEquals(SUBKEY.fingerprint, item.value)
        assertEquals(listOf(SUBKEY.fingerprint, PRIMARY.fingerprint), item.items.map { it.key })
        assertEquals(listOf<String?>("Ed25519", "RSA 4096-bit"), item.items.map { it.text })
        screen.answer(ConfirmationResult.Confirm(mapOf(item.key to PRIMARY.fingerprint)))

        assertEquals(PRIMARY.fingerprint, screen.openedEditor().keyPair?.publicKey?.fingerprint)
    }

    @Test
    fun `a cancelled dialog copies nothing`() = runTest {
        val screen = Screen(this)
        screen.click(listOf(SUBKEY))
        screen.answer(ConfirmationResult.Deny)

        // Only the dialog itself.
        assertEquals(1, screen.scope.intents.size)
        assertTrue(screen.scope.messages.isEmpty())
    }

    @Test
    fun `a key that cannot be copied shows an error`() = runTest {
        val screen = Screen(this)
        screen.click(listOf(SUBKEY.copy(fingerprint = UNUSABLE_FINGERPRINT)))
        screen.answer(ConfirmationResult.Confirm(emptyMap()))

        assertEquals(1, screen.scope.intents.size)
        assertEquals(ToastMessage.Type.ERROR, screen.scope.messages.single().type)
    }

    private class Screen(private val testScope: TestScope) {
        val scope = AddStateTestScope(testScope.backgroundScope)

        private var job: Job? = null

        private val actionScope = object : RememberStateFlowScope by scope {
            override fun action(block: suspend () -> Unit) {
                job = testScope.launch { block() }
            }
        }

        fun click(keys: List<GpgSshKey>) {
            val cipher = createSecret(
                id = "cipher",
                name = "Work",
                type = DSecret.Type.GpgKey,
                gpgKey = DSecret.GpgKey(privateKeyArmored = PRIVATE_KEY),
            )
            val action = actionScope.cipherCreateSshKeyFromGpgKeyAction(
                confirmationRouteFactory = ConfirmationRouteFactoryDefault,
                keyPairGenerator = FakeKeyPairGenerator,
                cipher = cipher,
                keys = keys,
            )
            action.onClick?.invoke()
            testScope.runCurrent()
        }

        fun openedDialog() = assertIs<ConfirmationRoute>(dialog().innerRoute).args

        suspend fun answer(result: ConfirmationResult) {
            dialog().resultTransmitter(result)
            job?.join()
        }

        fun openedEditor() = assertIs<AddRouteImpl>(
            assertIs<NavigationIntent.NavigateToRoute>(scope.intents.last()).route,
        ).args

        @Suppress("UNCHECKED_CAST")
        private fun dialog(): RouteResultReceiver<ConfirmationResult> {
            val intent = assertIs<NavigationIntent.NavigateToRoute>(scope.intents.single())
            return intent.route as RouteResultReceiver<ConfirmationResult>
        }
    }

    /** Names the SSH key after the GPG key that it was made from. */
    private object FakeKeyPairGenerator : TestKeyPairGenerator() {
        override fun fromGpgKey(
            privateKeyArmored: String,
            fingerprint: String,
        ): KeyParameterRawZero {
            assertEquals(PRIVATE_KEY, privateKeyArmored)
            check(fingerprint != UNUSABLE_FINGERPRINT)
            return fakeSshKeyPair(fingerprint = fingerprint)
        }

        override fun populate(keyPair: KeyParameterRawZero): KeyPair = keyPair as KeyPair
    }

    private companion object {
        const val PRIVATE_KEY = "private"
        const val UNUSABLE_FINGERPRINT = "AA00"

        val SUBKEY = GpgSshKey(
            fingerprint = "AA01",
            keyId = "AA01",
            primary = false,
            type = KeyPair.Type.ED25519,
            bitStrength = 256,
        )
        val PRIMARY = GpgSshKey(
            fingerprint = "AA02",
            keyId = "AA02",
            primary = true,
            type = KeyPair.Type.RSA,
            bitStrength = 4096,
        )
    }
}
