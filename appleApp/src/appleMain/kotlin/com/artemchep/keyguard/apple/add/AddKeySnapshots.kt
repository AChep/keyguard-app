package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.apple.model.toFieldSnapshot
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.gpgkey.userids.GpgUserIdsState
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.res.*

internal fun AddFormSnapshotBuilder.passkeySnapshot(item: EditorItem.Passkey): AddItemSnapshot {
    val pk = item.state.value.passkey
    return snapshot(
        item.id,
        AddItemKind.PASSKEY,
        passkeyName = pk?.userDisplayName ?: pk?.userName ?: pk?.rpName ?: pk?.rpId,
        actions = actionList("${item.id}:opt", item.options),
    )
}

internal fun AddFormSnapshotBuilder.sshKeySnapshot(item: EditorItem.SshKey): AddItemSnapshot {
    val st = item.state.value
    actionHandlers["${item.id}:import"] = st.onImport
    keyTargets[item.id] = AddKeyTarget(AddItemKind.SSH_KEY) { result ->
        if (result is GetPasswordResult.AsyncKey) {
            item.state.value.onChange(result.keyPair)
            true
        } else {
            false
        }
    }
    val kp = st.keyPair
    return snapshot(
        item.id,
        AddItemKind.SSH_KEY,
        sshKey = AddSshKeySnapshot(
            publicKey = kp?.publicKey.orEmpty(),
            privateKey = kp?.privateKey.orEmpty(),
            fingerprint = kp?.fingerprint.orEmpty(),
            hasKey = !kp?.privateKey.isNullOrBlank() || !kp?.publicKey.isNullOrBlank(),
            canChange = true,
        ),
        actions = listOf(AddActionSnapshot("${item.id}:import", "", false)),
    )
}

internal suspend fun AddFormSnapshotBuilder.gpgKeySnapshot(item: EditorItem.GpgKey): AddItemSnapshot {
    val st = item.state.value
    actionHandlers["${item.id}:import"] = st.onImport
    if (st.enabled) {
        keyTargets[item.id] = AddKeyTarget(AddItemKind.GPG_KEY) { result ->
            val current = item.state.value
            if (current.enabled && result is GetPasswordResult.AsyncGpgKey) {
                current.onChange(result.gpgKey)
                true
            } else {
                false
            }
        }
    }
    // Keep the row while a mutation is in progress; only its handler goes away.
    val userIdsAction = st.identityManagement?.let { row ->
        val id = "${item.id}:userIds"
        row.onClick?.let { actionHandlers[id] = it }
        AddGpgUserIdActionSnapshot(
            id = id,
            title = textResource(Res.string.gpg_key_user_ids, leContext),
            enabled = row.onClick != null,
            destructive = false,
        )
    }
    val key = st.gpgKey
    return snapshot(
        item.id,
        AddItemKind.GPG_KEY,
        gpgKey = AddGpgKeySnapshot(
            publicKey = key?.publicKeyArmored.orEmpty(),
            privateKey = key?.privateKeyArmored.orEmpty(),
            fingerprint = key?.fingerprint.orEmpty(),
            hasKey = !key?.privateKeyArmored.isNullOrBlank() || !key?.publicKeyArmored.isNullOrBlank(),
            canChange = st.enabled,
            userIdsAction = userIdsAction,
            userIdsSummary = listOfNotNull(st.identityManagement?.value, st.identityManagement?.text)
                .joinToString("\n").takeIf { it.isNotEmpty() },
            userIds = st.userIds?.toSnapshot("${item.id}:userIds", actionHandlers, fieldHandlers),
        ),
        actions = listOf(AddActionSnapshot("${item.id}:import", "", false)),
    )
}

private fun GpgUserIdsState.toSnapshot(
    prefix: String,
    actions: MutableMap<String, () -> Unit>,
    fields: MutableMap<String, (String) -> Unit>,
): AddGpgUserIdsSnapshot {
    fun action(value: GpgUserIdsState.Action): AddGpgUserIdActionSnapshot {
        val id = "$prefix:${value.id}"
        value.onClick?.let { actions[id] = it }
        return AddGpgUserIdActionSnapshot(id, value.title, value.onClick != null, value.destructive)
    }
    fun identity(value: GpgUserIdsState.Identity) = AddGpgIdentitySnapshot(
        id = value.id,
        value = value.value,
        status = value.status,
        actions = value.actions.map(::action),
    )
    return AddGpgUserIdsSnapshot(
        title = title,
        message = message,
        error = error,
        busy = busy,
        loading = loading,
        page = when (page) {
            GpgUserIdsState.Page.List -> AddGpgUserIdsPage.LIST
            GpgUserIdsState.Page.Edit -> AddGpgUserIdsPage.EDIT
            GpgUserIdsState.Page.Revoke -> AddGpgUserIdsPage.REVOKE
        },
        identities = identities.map(::identity),
        history = history.map(::identity),
        fields = this.fields.map { field ->
            AddGpgUserIdFieldSnapshot(
                field = field.value.toFieldSnapshot(
                    fields,
                    id = "$prefix:field:${field.value.textRevision}:${field.id}",
                ),
                label = field.label,
                kind = when (field.kind) {
                    GpgUserIdsState.Field.Kind.Name -> AddGpgUserIdFieldKind.NAME
                    GpgUserIdsState.Field.Kind.Email -> AddGpgUserIdFieldKind.EMAIL
                    GpgUserIdsState.Field.Kind.Raw -> AddGpgUserIdFieldKind.RAW
                },
            )
        },
        add = add?.let(::action),
        formats = formats.map { AddGpgUserIdFormatSnapshot(it.key, action(it.action), it.selected) },
        confirm = confirm?.let(::action),
        back = action(back),
    )
}
