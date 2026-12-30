package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.applink.ItemReceiveSession
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.dialog.DialogController
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import org.koin.core.scope.Scope

/**
 * The add and edit forms of items and Sends. Reached through [KeyguardCore.addItem].
 */
class KeyguardAddItemCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val context get() = controllers.context
    private val addItemController get() = controllers.addItemController

    private fun DialogController.formNavigationInterceptor(sessionKoin: Scope) =
        controllers.formNavigationInterceptor(this, sessionKoin)

    // Add / edit form (cipher and Send)

    fun makeAddCipherSession(
        type: String,
        name: String? = null,
        username: String? = null,
        password: String? = null,
    ): AddFormSession = makeAddFormSession { controller, publish, onClose ->
        controller.observeAddCipher(type, name, username, password, onClose, publish)
    }

    fun makeAddSendSession(type: String): AddFormSession = makeAddFormSession { controller, publish, onClose ->
        controller.observeAddSend(type, onClose, publish)
    }

    fun makeReceivedItemSession(receiver: ItemReceiveSession): AddFormSession? {
        val review = receiver.beginReview() ?: return null
        return makeAddFormSession(onDispose = review::close) { controller, publish, onClose ->
            controller.observeCipherForm(AddRoute.Args(received = review), publish, onClose)
        }
    }

    fun makeEditCipherSession(requestId: String): AddFormSession =
        makeAddFormSession(requestId) { controller, publish, onClose ->
            controller.observeEditCipher(requestId, onClose, publish)
        }

    fun makeEditSendSession(requestId: String): AddFormSession =
        makeAddFormSession(requestId) { controller, publish, onClose ->
            controller.observeEditSend(requestId, onClose, publish)
        }

    private fun makeAddFormSession(
        requestId: String? = null,
        onDispose: () -> Unit = {},
        observe: (
            AddItemController,
            (AddItemFormSnapshot, AddFormActions) -> Unit,
            () -> Unit,
        ) -> KeyguardCancellable,
    ): AddFormSession {
        val dialogs = controllers.newFormDialogController()
        val controller = AddItemController(context).apply {
            navigationInterceptorProvider = { sessionKoin -> dialogs.formNavigationInterceptor(sessionKoin) }
        }
        if (requestId != null) addItemController.copyEditRequest(requestId, controller)
        return AddFormSession(
            ctx = context,
            controller = controller,
            dialogController = dialogs,
            subscribe = { publish, onClose -> observe(controller, publish, onClose) },
            onDispose = {
                if (requestId != null) addItemController.clearEditForm(requestId)
                onDispose()
            },
        )
    }

    fun setEditFormRequestHandler(handler: ((AddEditFormRequest) -> Unit)?) =
        addItemController.setEditFormRequestHandler(handler)

    fun setAddDatePickerRequestHandler(handler: ((AddDatePickerRequest) -> Unit)?) =
        addItemController.setAddDatePickerRequestHandler(handler)

    fun resolveAddDatePicker(requestId: String, year: Int, month: Int, day: Int, hour: Int, minute: Int) =
        addItemController.resolveAddDatePicker(requestId, year, month, day, hour, minute)

    fun cancelAddDatePicker(requestId: String) = addItemController.cancelAddDatePicker(requestId)
}
