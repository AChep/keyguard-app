package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.AddUriCipherRequest
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.AddCipherUsedAutofillHistory
import com.artemchep.keyguard.common.usecase.AddUriCipher
import com.artemchep.keyguard.common.usecase.GetAutofillSaveUri
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.isEmpty
import com.artemchep.keyguard.di.resolve
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * After a fill, records the use of the item, see [addAutofillHistory], and
 * adds the app or the website of the [uriRequest] to it, see
 * [addAutofillUri]. Without an app or a website there is nothing to add.
 * Each runs in the [scope], so it outlives the screen that filled.
 */
fun launchAutofillPostFill(
    scope: CoroutineScope,
    getVaultSession: GetVaultSession,
    historyRequest: AddCipherOpenedHistoryRequest,
    uriRequest: AddUriCipherRequest,
    forceAddUri: Boolean,
) {
    scope.launch {
        addAutofillHistory(
            getVaultSession = getVaultSession,
            request = historyRequest,
        )
    }
    if (!uriRequest.isEmpty()) {
        scope.launch {
            addAutofillUri(
                getVaultSession = getVaultSession,
                request = uriRequest,
                forceAddUri = forceAddUri,
            )
        }
    }
}

/**
 * Adds the app or the website of the [request] to the item that was
 * filled, if [forceAddUri] is `true` or the option to save URIs is on.
 * Does nothing while the vault is locked.
 */
suspend fun addAutofillUri(
    getVaultSession: GetVaultSession,
    request: AddUriCipherRequest,
    forceAddUri: Boolean,
) {
    val session = getVaultSession().first() as? MasterSession.Key
        ?: return

    val getAutofillSaveUri = session.session.resolve { get<GetAutofillSaveUri>() }
        ?: return
    // Check if the option to save uris is actually
    // enabled.
    val shouldSaveUri = forceAddUri ||
            getAutofillSaveUri().first()
    if (shouldSaveUri) {
        val addUriCipher = session.session.resolve { get<AddUriCipher>() }
        addUriCipher
            ?.invoke(request)
            ?.bind()
    }
}

/**
 * Records that the item of the [request] was used to autofill.
 * Does nothing while the vault is locked.
 */
suspend fun addAutofillHistory(
    getVaultSession: GetVaultSession,
    request: AddCipherOpenedHistoryRequest,
) {
    val session = getVaultSession().first() as? MasterSession.Key
        ?: return

    val addCipherUsedAutofillHistory = session.session.resolve { get<AddCipherUsedAutofillHistory>() }
        ?: return
    addCipherUsedAutofillHistory
        .invoke(request)
        .bind()
}
