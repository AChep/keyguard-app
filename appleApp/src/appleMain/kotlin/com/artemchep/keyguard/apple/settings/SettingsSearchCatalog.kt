package com.artemchep.keyguard.apple.settings

import com.artemchep.keyguard.feature.home.settings.SettingsDestination
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.unlock_biometric_title
import org.jetbrains.compose.resources.StringResource

internal data class SettingsSearchCapabilities(
    val macOS: Boolean,
    val biometric: Boolean,
    val fido2: Boolean,
    val yubiKey: Boolean,
    val store: Boolean = false,
    val appInformation: AppInformationSnapshot = AppInformationSnapshot.empty,
)

/** Metadata only: no Compose content, preference values, accounts, or vault data. */
internal object SettingsSearchCatalog {
    suspend fun entries(
        categories: List<SettingsItemSnapshot>,
        capabilities: SettingsSearchCapabilities,
        biometricTitle: String,
        text: suspend (StringResource, List<Any>) -> String,
    ): List<SettingsSearchEntrySnapshot> {
        // The native biometric label (Touch ID / Face ID) replaces the generic one.
        val resolve: suspend (StringResource, List<Any>) -> String = { res, args ->
            if (res == Res.string.unlock_biometric_title) biometricTitle else text(res, args)
        }
        // Notifications is a placeholder in the native apps, even when the development
        // catalog exposes it. Search only offers usable destinations.
        val availableCategories = categories.filter {
            it.kind == SettingsItemKind.ACTION && it.id != SettingsDestination.NOTIFICATIONS.id
        }
        val categoriesById = availableCategories.associateBy { it.id }
        val categoryEntries = availableCategories.map { category ->
            SettingsSearchEntrySnapshot(
                category.id, category.title, category.id, null, null, category.text.orEmpty(), "",
            )
        }
        val controls = SettingsSearchTarget.entries.mapNotNull { target ->
            val category = categoriesById[target.categoryId] ?: return@mapNotNull null
            if (!target.availability.supported(capabilities)) return@mapNotNull null
            val args = listOfNotNull(target.protocol?.let { resolve(it, emptyList()) })
            SettingsSearchEntrySnapshot(
                id = target.name,
                title = resolve(target.title, args),
                categoryId = category.id,
                target = target,
                path = listOfNotNull(category.title, target.section?.let { resolve(it, args) }).joinToString(" › "),
                description = target.description?.let { resolve(it, args) }.orEmpty(),
                keywords = target.keywords.map { resolve(it, emptyList()) }.joinToString(" "),
            )
        }
        return categoryEntries + controls
    }
}
