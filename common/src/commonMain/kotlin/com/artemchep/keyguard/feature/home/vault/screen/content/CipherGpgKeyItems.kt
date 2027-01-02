package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.material.icons.outlined.Key
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.GpgKeyserverVerificationStatus
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicSubKeyInfo
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.gpgagent.chunkedGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPrivateKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgKeygrip
import com.artemchep.keyguard.common.service.gpgagent.parseGpgAgentMetadataOrNull
import com.artemchep.keyguard.common.service.gpgagent.toGpgFingerprintUriOrNull
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GpgKeyPrivateExport
import com.artemchep.keyguard.common.usecase.GpgKeyPublicExport
import com.artemchep.keyguard.feature.generator.gpgkey.GpgKeyActions
import com.artemchep.keyguard.feature.gpgkey.createGpgKeyCapabilitiesRow
import com.artemchep.keyguard.feature.gpgkey.createGpgKeyDateRows
import com.artemchep.keyguard.feature.gpgkey.createGpgKeyStatusInfoItem
import com.artemchep.keyguard.feature.gpgkey.createGpgSubKeyItems
import com.artemchep.keyguard.feature.gpgkey.displayUserIds
import com.artemchep.keyguard.feature.gpgkey.formatGpgAlgorithm
import com.artemchep.keyguard.feature.gpgkey.primaryUserId
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** Parses the public key of the GPG key of the item, or returns `null` if it has no valid one. */
internal suspend fun DSecret.parseGpgKeyInfo(parser: GpgPublicKeyParser): GpgPublicKeyInfo? {
    val armored = getGpgAgentPublicKeyArmored()
        ?.takeIf { it.isNotBlank() }
        ?: return null
    return withContext(Dispatchers.Default) {
        runCatchingNonFatal {
            parser.parsePrimaryKeyInfo(
                armored = armored,
                fingerprint = getGpgAgentFingerprint(),
            )
        }.getOrNull()
    }
}

/**
 * The rows of the GPG key of [cipher]. Only an item of the vault shows its
 * keyserver status and can save its keys; a copy of an item can only copy them.
 */
internal fun RememberStateFlowScope.cipherGpgKeyItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    createGpgKeyItems(context, cipher)
        .forEach { item ->
            emit(item)
        }
}

private suspend fun RememberStateFlowScope.createGpgKeyItems(
    context: CipherContentContext,
    cipher: DSecret,
): List<VaultViewItem> {
    val services = context.services
    val display = context.display
    val secrecy = context.secrecy
    val keyserverState = context.vault?.gpgKeyserverState
    val gpgFingerprint = cipher.getGpgAgentFingerprint()
        ?.normalizeGpgFingerprint()
        ?.takeIf { it.isNotEmpty() }
    val gpgPublicKeyArmored = cipher.getGpgAgentPublicKeyArmored()
        ?.takeIf { it.isNotBlank() }
    val gpgPrivateKeyArmored = cipher.getGpgAgentPrivateKeyArmored()
        ?.takeIf { it.isNotBlank() }
    val gpgMetadataKeys = cipher.parseGpgAgentMetadataOrNull()
        ?.certificates
        .orEmpty()
        .flatMap { it.components }
    val parsedGpgKey = context.gpgKeyInfo
    val hasGpgKey = gpgPublicKeyArmored != null ||
            gpgPrivateKeyArmored != null ||
            gpgFingerprint != null ||
            gpgMetadataKeys.isNotEmpty()
    if (!hasGpgKey) {
        return emptyList()
    }

    val items = mutableListOf<VaultViewItem>()

    parsedGpgKey
        ?.let { key ->
            createGpgKeyStatusInfoItem(
                key = key,
                now = context.now,
                idPrefix = display.id("info.gpg"),
            )
        }
        ?.let { items += it }

    val gpgUserIds = parsedGpgKey
        ?.displayUserIds()
        .orEmpty()
    val gpgPrimaryUserId = parsedGpgKey
        ?.primaryUserId()

    val effectiveGpgFingerprint = gpgFingerprint
        ?: parsedGpgKey
            ?.fingerprint
            ?.normalizeGpgFingerprint()
            ?.takeIf { it.isNotEmpty() }
        ?: gpgMetadataKeys.firstNotNullOfOrNull { key ->
            key.fingerprint
                .normalizeGpgFingerprint()
                .takeIf { it.isNotEmpty() }
        }
    if (effectiveGpgFingerprint != null) {
        val value = effectiveGpgFingerprint.chunkedGpgFingerprint()
        items += create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("gpg.fingerprint"),
            accountId = context.account.id,
            title = translate(Res.string.fingerprint),
            value = value,
            maxLines = 2,
            monospace = true,
            colorize = true,
            elevated = true,
            barcodeValue = effectiveGpgFingerprint.toGpgFingerprintUriOrNull() ?: value,
        )
    }

    val gpgKeyId = parsedGpgKey
        ?.keyId
        ?.normalizeGpgFingerprint()
        ?.takeIf { it.isNotEmpty() }
    if (gpgKeyId != null) {
        items += create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("gpg.keyId"),
            accountId = context.account.id,
            title = translate(Res.string.key_id),
            value = gpgKeyId.chunkedGpgFingerprint(),
            maxLines = 1,
            monospace = true,
            colorize = true,
            elevated = true,
        )
    }

    // Not chunked: the keygrip should match the output of
    // gpg --with-keygrip and be pasteable into sshcontrol.
    val gpgKeygrip = parsedGpgKey
        ?.keygrip
        ?.normalizeGpgKeygrip()
        ?.takeIf { it.isNotEmpty() }
    if (gpgKeygrip != null) {
        items += create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("gpg.keygrip"),
            accountId = context.account.id,
            title = translate(Res.string.keygrip),
            value = gpgKeygrip,
            maxLines = 2,
            monospace = true,
            colorize = true,
            elevated = true,
        )
    }

    if (gpgPublicKeyArmored != null) {
        items += create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("gpg.publicKeyArmored"),
            accountId = context.account.id,
            title = translate(Res.string.public_key),
            value = gpgPublicKeyArmored,
            shortcut = KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
            ),
            copyTitle = Res.string.copy_public_key.wrap(),
            copyType = CopyText.Type.PUBLIC_KEY,
            maxLines = 4,
            monospace = true,
            elevated = true,
            onBuildActions = context.vault?.gpgPublicKeyExport?.let { export ->
                // lambda
                {
                    this += GpgKeyActions.savePublicKey(
                        request = GpgKeyPublicExport.Request(
                            fingerprint = effectiveGpgFingerprint.orEmpty(),
                            publicKeyArmored = gpgPublicKeyArmored,
                        ),
                        publicKeyExport = export,
                    )
                }
            },
        )
    }
    if (gpgPrivateKeyArmored != null) {
        items += create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("gpg.privateKeyArmored"),
            accountId = context.account.id,
            title = translate(Res.string.private_key),
            value = gpgPrivateKeyArmored,
            shortcut = KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
                isShiftPressed = true,
            ),
            verify = secrecy.secretVerify(),
            copyTitle = Res.string.copy_unencrypted_private_key.wrap(),
            copyType = CopyText.Type.PRIVATE_KEY,
            maxLines = 4,
            monospace = true,
            elevated = true,
            visibility = secrecy.secretVisibility(),
            onBuildActions = context.vault?.gpgPrivateKeyExport?.let { export ->
                // lambda
                {
                    this += GpgKeyActions.savePrivateKey(
                        request = GpgKeyPrivateExport.Request(
                            fingerprint = effectiveGpgFingerprint.orEmpty(),
                            privateKeyArmored = gpgPrivateKeyArmored,
                        ),
                        privateKeyExport = export,
                    )
                }
            },
        )
    }

    val gpgAlgorithms = buildList {
        parsedGpgKey
            ?.formatGpgAlgorithm()
            ?.let { this += it }
        gpgMetadataKeys.forEach { key ->
            key.algorithm
                .takeIf { it.isNotBlank() }
                ?.let { this += it }
        }
    }.distinct()
    val gpgDetailRows = mutableListOf<VaultViewItem.Table.Row>()
    if (gpgAlgorithms.isNotEmpty()) {
        gpgDetailRows += VaultViewItem.Table.Row(
            title = translate(Res.string.algorithm),
            value = gpgAlgorithms.joinToString(separator = "\n"),
        )
    }
    if (parsedGpgKey != null) {
        gpgDetailRows += createGpgKeyDateRows(
            key = parsedGpgKey,
            dateFormatter = services.dateFormatter,
        )
    }
    // Persisted agent operations describe algorithm support, not present
    // policy authorization, so only the parser's verdict counts here.
    createGpgKeyCapabilitiesRow(
        canSign = parsedGpgKey?.canSign == true,
        canEncrypt = parsedGpgKey?.canEncrypt == true,
        canAuthenticate = parsedGpgKey?.canAuthenticate == true,
    )?.let { gpgDetailRows += it }
    val gpgKeyMaterialText = when {
        gpgPrivateKeyArmored != null && gpgPublicKeyArmored != null -> "sec/pub"
        gpgPrivateKeyArmored != null -> "sec"
        gpgPublicKeyArmored != null -> "pub"
        else -> null
    }
    if (gpgKeyMaterialText != null) {
        gpgDetailRows += VaultViewItem.Table.Row(
            title = translate(Res.string.gpg_key_sec_pub),
            value = gpgKeyMaterialText,
        )
    }
    if (gpgDetailRows.isNotEmpty()) {
        items += VaultViewItem.Table(
            id = display.id("gpg.details"),
            elevation = 1.dp,
            rows = gpgDetailRows,
        )
    }

    items += createGpgSubKeyItems(
        subKeys = parsedGpgKey
            ?.subKeys
            .orEmpty(),
        now = context.now,
        dateFormatter = services.dateFormatter,
        idPrefix = display.id("gpg"),
        dropdown = { subKey -> createGpgSubKeyDropdown(context, subKey) },
    )

    if (gpgUserIds.isNotEmpty()) {
        items += VaultViewItem.Section(
            id = display.id("gpg.userIds.section"),
            text = translate(Res.string.gpg_key_user_ids),
        )
        val primaryLabel = translate(Res.string.gpg_user_ids_primary)
        gpgUserIds.forEachIndexed { index, userId ->
            items += create(
                copy = context.copy,
                cryptoGenerator = services.cryptoGenerator,
                cipherLocalId = cipher.id,
                id = display.id("gpg.userId.$index"),
                accountId = context.account.id,
                title = null,
                value = userId,
                label = primaryLabel.takeIf { userId == gpgPrimaryUserId },
                maxLines = 4,
                elevated = true,
            )
        }
    }

    // Same grouping and labels as the
    // User IDs screen.
    val gpgUserIdHistory = parsedGpgKey
        ?.userIdHistory
        .orEmpty()
        .map { it.copy(userId = it.userId.trim()) }
        .filter { it.userId.isNotEmpty() && it.userId !in gpgUserIds }
        .distinctBy { it.userId }
    if (gpgUserIdHistory.isNotEmpty()) {
        items += VaultViewItem.Section(
            id = display.id("gpg.userIdHistory.section"),
            text = translate(Res.string.gpg_user_ids_history),
        )
        val revokedLabel = translate(Res.string.revoked)
        val inactiveLabel = translate(Res.string.gpg_user_ids_inactive)
        gpgUserIdHistory.forEachIndexed { index, identity ->
            items += create(
                copy = context.copy,
                cryptoGenerator = services.cryptoGenerator,
                cipherLocalId = cipher.id,
                id = display.id("gpg.userIdHistory.$index"),
                accountId = context.account.id,
                title = null,
                value = identity.userId,
                label = if (identity.revoked) revokedLabel else inactiveLabel,
                maxLines = 4,
                elevated = true,
            )
        }
    }

    if (keyserverState != null) {
        val keyserverRows = mutableListOf<VaultViewItem.Table.Row>()
        keyserverState.sourceKeyserver
            ?.takeIf { it.isNotBlank() }
            ?.let { keyserver ->
                keyserverRows += VaultViewItem.Table.Row(
                    title = translate(Res.string.pref_item_gpg_keyserver_url_title),
                    value = keyserver,
                )
            }
        val keyserverStatus = when (keyserverState.verificationStatus) {
            GpgKeyserverVerificationStatus.VERIFIED -> Res.string.gpg_keyserver_status_verified
            GpgKeyserverVerificationStatus.FOUND_UNVERIFIED -> Res.string.gpg_keyserver_status_found_unverified
            GpgKeyserverVerificationStatus.NOT_FOUND -> Res.string.gpg_keyserver_status_not_found
            GpgKeyserverVerificationStatus.REVOKED -> Res.string.revoked
            GpgKeyserverVerificationStatus.UNKNOWN -> null
        }
        if (keyserverStatus != null) {
            keyserverRows += VaultViewItem.Table.Row(
                title = translate(Res.string.status),
                value = translate(keyserverStatus),
            )
        }
        keyserverState.lastCheckedAt?.let { checkedAt ->
            keyserverRows += VaultViewItem.Table.Row(
                title = translate(Res.string.gpg_keyserver_last_checked),
                value = services.dateFormatter.formatDateTime(checkedAt),
            )
        }
        keyserverState.lastRefreshedAt?.let { refreshedAt ->
            keyserverRows += VaultViewItem.Table.Row(
                title = translate(Res.string.gpg_keyserver_last_refreshed),
                value = services.dateFormatter.formatDateTime(refreshedAt),
            )
        }
        if (keyserverRows.isNotEmpty()) {
            items += VaultViewItem.Section(
                id = display.id("gpg.keyserver.section"),
                text = translate(Res.string.gpg_keyserver_status_title),
            )
            items += VaultViewItem.Table(
                id = display.id("gpg.keyserver"),
                elevation = 1.dp,
                rows = keyserverRows,
            )
        }
    }

    return items
}

private fun createGpgSubKeyDropdown(
    context: CipherContentContext,
    subKey: GpgPublicSubKeyInfo,
): List<ContextItem> = buildContextItems {
    section {
        // Not chunked: GnuPG and Git expect the
        // fingerprint without spaces.
        this += context.copy.FlatItemAction(
            id = "gpg.subKey.copyFingerprint",
            title = Res.string.copy_fingerprint.wrap(),
            value = subKey.fingerprint
                .normalizeGpgFingerprint()
                .takeIf { it.isNotEmpty() },
            type = CopyText.Type.FINGERPRINT,
        )
    }
    section {
        this += context.vault?.gpgSshKeyActions?.get(subKey.fingerprint)
    }
}
