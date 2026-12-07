package com.artemchep.keyguard.apple.authrequest

import com.artemchep.keyguard.apple.model.VaultAlertSeverity
import com.artemchep.keyguard.apple.model.VaultItemSnapshot
import com.artemchep.keyguard.apple.model.alertSeverity
import com.artemchep.keyguard.apple.model.buildVaultItemSnapshots
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.authrequest.AuthRequestDeviceKind
import com.artemchep.keyguard.feature.authrequest.AuthRequestItem
import com.artemchep.keyguard.feature.authrequest.AuthRequestState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.platform.LeContext

/**
 * The access request screens: the pending requests of an account, or one request to confirm
 * or deny. The actions go to [AuthRequestSession.invokeAction].
 */
data class AuthRequestScreenSnapshot(
    /** `false` until the first rows arrive. */
    val loaded: Boolean,
    /** Whether a reload asked by [reloadActionId] is running. */
    val reloading: Boolean,
    /** Loads the requests from the server again; `null` while a reload is not offered. */
    val reloadActionId: String?,
    val rows: List<AuthRequestRowSnapshot>,
) {
    companion object {
        val empty = AuthRequestScreenSnapshot(
            loaded = false,
            reloading = false,
            reloadActionId = null,
            rows = emptyList(),
        )
    }
}

/** Discriminator for the flat [AuthRequestRowSnapshot]. */
enum class AuthRequestRowKind {
    /** A pending request; opens its details. */
    REQUEST,

    /** A detail with an icon, such as the account a request asks for. */
    FIELD,

    /** A banner of [AuthRequestRowSnapshot.severity]. */
    NOTE,

    /** How to answer a request, under the rows it explains. */
    HINT,

    /** The deny and confirm buttons of a request. */
    ACTIONS,

    /** A gap between two groups of rows. */
    SECTION,

    /** A row of the vault item detail, such as a detail of the request or its fingerprint phrase. */
    VAULT_ITEM,
}

/** One row of the access request screens; the populated fields depend on [kind]. */
data class AuthRequestRowSnapshot(
    val id: String,
    val kind: AuthRequestRowKind,
    /** REQUEST: the device that sent the request. FIELD: the title of the detail. */
    val title: String? = null,
    /** FIELD: the value of the detail. NOTE / HINT: the text. */
    val text: String? = null,
    /** FIELD only: a second line, such as the server of the account; `null` if there is none. */
    val subtitle: String? = null,
    /** REQUEST only: the kind of the device, for its icon. */
    val deviceKind: AuthRequestDeviceKind? = null,
    /** REQUEST only: the fingerprint phrase to compare. */
    val fingerprint: String? = null,
    /** REQUEST only: the address the request came from; `null` if unknown. */
    val ipAddress: String? = null,
    /** REQUEST only: when the request was sent, in milliseconds since the epoch; 0 for other kinds. */
    val creationDateMs: Long = 0L,
    /** REQUEST only: opens the details of the request. */
    val clickActionId: String? = null,
    /** NOTE only: the emphasis of the banner. */
    val severity: VaultAlertSeverity? = null,
    /** ACTIONS only: the title of the deny button. */
    val denyText: String? = null,
    /** ACTIONS only: the title of the confirm button. */
    val confirmText: String? = null,
    /** ACTIONS only: denies the request. */
    val denyActionId: String? = null,
    /** ACTIONS only: confirms the request. */
    val confirmActionId: String? = null,
    /**
     * ACTIONS only: when the request expires, in milliseconds since the epoch, counted down on
     * the confirm button; 0 for other kinds.
     */
    val expirationDateMs: Long = 0L,
    /** ACTIONS only: a denial is being sent. */
    val denying: Boolean = false,
    /** ACTIONS only: a confirmation is being sent. */
    val confirming: Boolean = false,
    /** VAULT_ITEM only: the row, with its actions such as Copy and Large Type. */
    val vaultItem: VaultItemSnapshot? = null,
)

/**
 * Side effect: registers every action closure into [actionHandlers] under the id the snapshot
 * carries, for [AuthRequestSession.invokeAction].
 */
internal suspend fun AuthRequestState.toSnapshot(
    leContext: LeContext,
    actionHandlers: MutableMap<String, () -> Unit>,
): AuthRequestScreenSnapshot {
    val reloadActionId = onReload?.let { onReload ->
        actionHandlers[RELOAD_ACTION_ID] = onReload
        RELOAD_ACTION_ID
    }
    val rows = when (val items = items) {
        is Loadable.Loading -> null
        is Loadable.Ok -> items.value.flatMap { item ->
            item.toRowSnapshots(leContext, actionHandlers)
        }
    }
    return AuthRequestScreenSnapshot(
        loaded = rows != null,
        reloading = reloading,
        reloadActionId = reloadActionId,
        rows = rows.orEmpty(),
    )
}

private suspend fun AuthRequestItem.toRowSnapshots(
    leContext: LeContext,
    actionHandlers: MutableMap<String, () -> Unit>,
): List<AuthRequestRowSnapshot> = when (this) {
    is AuthRequestItem.Request -> listOf(toRowSnapshot(actionHandlers))
    is AuthRequestItem.Field -> listOf(
        AuthRequestRowSnapshot(
            id = id,
            kind = AuthRequestRowKind.FIELD,
            title = title,
            text = value,
            subtitle = text,
        ),
    )

    is AuthRequestItem.Note -> listOf(
        AuthRequestRowSnapshot(
            id = id,
            kind = AuthRequestRowKind.NOTE,
            text = text,
            severity = type.alertSeverity,
        ),
    )

    is AuthRequestItem.Hint -> listOf(
        AuthRequestRowSnapshot(
            id = id,
            kind = AuthRequestRowKind.HINT,
            text = text,
        ),
    )

    is AuthRequestItem.Actions -> listOf(toRowSnapshot(actionHandlers))
    is AuthRequestItem.Section -> listOf(AuthRequestRowSnapshot(id = id, kind = AuthRequestRowKind.SECTION))
    // A table flattens into a row per detail.
    is AuthRequestItem.Table -> vaultItemRows(table, leContext, actionHandlers)
    is AuthRequestItem.Fingerprint -> vaultItemRows(value, leContext, actionHandlers)
}

private fun AuthRequestItem.Request.toRowSnapshot(
    actionHandlers: MutableMap<String, () -> Unit>,
): AuthRequestRowSnapshot {
    val clickActionId = "$id:onclick"
    actionHandlers[clickActionId] = onClick
    return AuthRequestRowSnapshot(
        id = id,
        kind = AuthRequestRowKind.REQUEST,
        title = device,
        deviceKind = deviceKind,
        fingerprint = fingerprint,
        ipAddress = ipAddress,
        creationDateMs = creationDate.toEpochMilliseconds(),
        clickActionId = clickActionId,
    )
}

private fun AuthRequestItem.Actions.toRowSnapshot(
    actionHandlers: MutableMap<String, () -> Unit>,
): AuthRequestRowSnapshot {
    val denyActionId = "$id:deny"
    val confirmActionId = "$id:confirm"
    actionHandlers[denyActionId] = onDeny
    actionHandlers[confirmActionId] = onConfirm
    return AuthRequestRowSnapshot(
        id = id,
        kind = AuthRequestRowKind.ACTIONS,
        denyText = denyText,
        confirmText = confirmText,
        denyActionId = denyActionId,
        confirmActionId = confirmActionId,
        expirationDateMs = expirationDate.toEpochMilliseconds(),
        denying = denying,
        confirming = confirming,
    )
}

private suspend fun vaultItemRows(
    item: VaultViewItem,
    leContext: LeContext,
    actionHandlers: MutableMap<String, () -> Unit>,
): List<AuthRequestRowSnapshot> = buildVaultItemSnapshots(
    items = listOf(item),
    notesText = null,
    leContext = leContext,
    actionHandlers = actionHandlers,
).map { snapshot ->
    AuthRequestRowSnapshot(
        id = snapshot.id,
        kind = AuthRequestRowKind.VAULT_ITEM,
        vaultItem = snapshot,
    )
}

private const val RELOAD_ACTION_ID = "reload"
