package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.service.environment.EnvironmentMount
import com.artemchep.keyguard.common.service.environment.EnvironmentMountStatus
import com.artemchep.keyguard.common.service.environment.environmentReferenceLookup
import com.artemchep.keyguard.common.service.environment.environmentReferenceTargets
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.EnvironmentReferenceResolution
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.editableDefinition
import com.artemchep.keyguard.feature.environments.mounts.createEnvironmentMountDropdown
import com.artemchep.keyguard.feature.environments.mounts.titleH
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The rows of the environment of [cipher]. A variable that reads its value
 * from another item shows that value only for an item of the vault; a copy
 * of an item shows only the item and the field it reads from. Only an item
 * of the vault lists its local .env files.
 */
@Suppress("LongMethod") // Kept whole, as the variables share the reference lookup.
internal fun RememberStateFlowScope.cipherEnvironmentItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    if (cipher.type != DSecret.Type.Environment) {
        return@flow
    }
    val display = context.display
    val secrecy = context.secrecy
    val vault = context.vault
    if (cipher.environment.editableDefinition() == null) {
        emit(
            VaultViewItem.Info(
                id = display.id("environment.unsupported"),
                name = translate(Res.string.cipher_type_environment),
                message = translate(Res.string.environments_error_unsupported_format),
            ),
        )
    }
    val variables = (cipher.environment as? EnvironmentPayload.Decoded)?.definition?.variables.orEmpty()
    if (variables.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = display.id("environment"),
            text = translate(Res.string.environments_variables),
        )
        emit(section)
    }
    val unsetText = translate(Res.string.environments_unset)
    val referenceTargets = environmentReferenceTargets(
        environment = cipher,
        ciphers = context.ciphers,
    )
    // The value of an item that asks for the master password
    // stays behind that item, so it is never shown here. A
    // copy of an item shows only the items it refers to.
    val referenceLookup = if (vault != null && !secrecy.hasCanNotSeePassword) {
        environmentReferenceLookup(
            targets = referenceTargets,
            collections = context.allCollections,
            denyReprompt = true,
        )
    } else {
        null
    }
    val visibility = secrecy.secretVisibility(concealed = true)
    variables.forEachIndexed { index, variable ->
        val source = variable.source
        val reference = if (source is EnvironmentValueSource.Reference) {
            createEnvironmentReference(
                context = context,
                reference = source,
                target = referenceTargets[source.cipherId],
            )
        } else {
            null
        }
        val value = when (source) {
            is EnvironmentValueSource.Reference ->
                (referenceLookup?.resolve(source) as? EnvironmentReferenceResolution.Value)
                    ?.value

            is EnvironmentValueSource.Literal -> source.value
            else -> null
        }
        val item = when {
            value != null -> create(
                copy = context.copy,
                cryptoGenerator = context.services.cryptoGenerator,
                cipherLocalId = cipher.id,
                id = display.id("environment.$index"),
                accountId = context.account.id,
                title = variable.name,
                value = value,
                verify = secrecy.verify,
                monospace = true,
                visibility = visibility,
                reference = reference,
            )

            // A withheld value can not be revealed or copied, the
            // reference leads to the item that holds it.
            reference != null -> VaultViewItem.Value(
                id = display.id("environment.$index"),
                title = variable.name,
                value = "",
                monospace = true,
                visibility = Visibility(
                    concealed = true,
                    hidden = true,
                ),
                reference = reference,
            )

            // Variables without a value have nothing to copy, so
            // they only list the name, grouped with the others.
            else -> VaultViewItem.Value(
                id = display.id("environment.$index"),
                title = null,
                value = variable.name,
                monospace = true,
                badge = VaultViewItem.Value.Badge(
                    text = unsetText,
                    score = 0.5f,
                ).takeIf { source == EnvironmentValueSource.Unset },
            )
        }
        emit(item)
    }

    if (vault != null) {
        emitAll(
            environmentMountItems(
                context = context,
                mountsSection = vault.mountsSection,
            ),
        )
    }
}

/** The enabled local .env files of this device, with their delivery status. */
internal data class EnvironmentMountsSection(
    val mounts: List<EnvironmentMount>,
    val statuses: Map<String, EnvironmentMountStatus>,
    val onDisable: (EnvironmentMount) -> Unit,
)

/** The local .env files that deliver this environment. */
private fun RememberStateFlowScope.environmentMountItems(
    context: CipherContentContext,
    mountsSection: EnvironmentMountsSection,
) = flow<VaultViewItem> {
    val display = context.display
    val mounts = mountsSection.mounts
    if (mounts.isEmpty()) {
        return@flow
    }
    val section = VaultViewItem.Section(
        id = display.id("environment.mounts"),
        text = translate(Res.string.environments_mounts),
    )
    emit(section)
    mounts.forEach { mount ->
        val status = mountsSection.statuses[mount.id] ?: EnvironmentMountStatus.Pending
        val item = VaultViewItem.Value(
            id = display.id("environment.mount.${mount.id}"),
            title = null,
            value = mount.path,
            monospace = true,
            leading = icon<RowScope>(Icons.Outlined.Description),
            badge = VaultViewItem.Value.Badge(
                text = translate(status.titleH()),
                score = when (status) {
                    EnvironmentMountStatus.Pending -> 0.5f
                    EnvironmentMountStatus.Ready -> 1f
                    EnvironmentMountStatus.Error -> 0f
                },
            ),
            // The view already shows the environment, so
            // there is no action to open it.
            dropdown = createEnvironmentMountDropdown(
                mount = mount,
                copier = context.copy,
                onOpen = null,
                onDisable = mountsSection.onDisable,
            ),
        )
        emit(item)
    }
}

/** The item and the field a variable reads its value from. */
private suspend fun RememberStateFlowScope.createEnvironmentReference(
    context: CipherContentContext,
    reference: EnvironmentValueSource.Reference,
    target: DSecret?,
): VaultViewItem.Value.Reference {
    val field = when (val field = reference.field) {
        EnvironmentFieldReference.Password -> translate(Res.string.password)
        is EnvironmentFieldReference.Custom -> field.name
    }
    return VaultViewItem.Value.Reference(
        item = target?.toVaultItemPresentation(
            appIcons = context.display.appIcons,
            websiteIcons = context.display.websiteIcons,
        ),
        field = field,
        onClick = if (target != null) {
            val vaultViewRouteFactory = context.services.vaultViewRouteFactory
            // lambda
            {
                navigateToCipher(vaultViewRouteFactory, target)
            }
        } else {
            null
        },
    )
}
