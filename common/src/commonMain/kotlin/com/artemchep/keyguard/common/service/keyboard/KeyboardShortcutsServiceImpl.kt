package com.artemchep.keyguard.common.service.keyboard

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.platform.WindowId
import kotlinx.collections.immutable.persistentMapOf

class KeyboardShortcutsServiceImpl(
    private val cryptoGenerator: CryptoGenerator,
) : KeyboardShortcutsService, KeyboardShortcutsServiceHost {
    private data class Registration(
        val windowId: WindowId,
        val block: (KeyPress) -> Boolean,
    )

    private var registrations = persistentMapOf<String, Registration>()

    override fun handle(windowId: WindowId, keyPress: KeyPress): Boolean =
        registrations.any { (_, registration) ->
            registration.windowId == windowId && registration.block(keyPress)
        }

    override fun register(
        windowId: WindowId,
        block: (KeyPress) -> Boolean,
    ): () -> Unit {
        val id = cryptoGenerator.uuid()
        val registration = Registration(
            windowId = windowId,
            block = block,
        )
        registrations = registrations.put(id, registration)
        return {
            registrations = registrations.remove(id)
        }
    }
}
