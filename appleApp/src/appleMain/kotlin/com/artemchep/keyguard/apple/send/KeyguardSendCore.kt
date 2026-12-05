package com.artemchep.keyguard.apple.send

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers

/**
 * The Send list and Send details. Reached through [KeyguardCore.send].
 */
class KeyguardSendCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val sendListController get() = controllers.sendListController
    private val sendDetailController get() = controllers.sendDetailController
    private val navigationStackController get() = controllers.navigationStackController

    // Send list / detail

    fun makeSendListSession(): SendListSession = sendListController.makeSession()

    /** A session for a filtered Send list pushed onto a navigation stack, such as an account's Sends. */
    fun makeEntrySendListSession(instanceId: Long): SendListSession =
        navigationStackController.makeEntrySendListSession(instanceId)

    fun makeSendDetailSession(itemId: String, accountId: String): SendDetailSession =
        sendDetailController.makeSession(itemId, accountId)
}
