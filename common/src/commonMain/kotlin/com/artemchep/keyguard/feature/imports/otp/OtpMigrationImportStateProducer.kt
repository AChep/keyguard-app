package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.generateAccentColors
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationEntry
import com.artemchep.keyguard.common.service.imports.impl.googleauthenticator.otpMigrationImportPlan
import com.artemchep.keyguard.common.usecase.ChangeCipherTotpById
import com.artemchep.keyguard.common.usecase.CommitImportPlan
import com.artemchep.keyguard.common.usecase.CommitImportPlanRequest
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.imports.chooseImportDestination
import com.artemchep.keyguard.feature.imports.commitErrorRes
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope
import kotlin.time.Clock

@Composable
fun produceOtpMigrationImportState(
    args: OtpMigrationImportRoute.Args,
): OtpMigrationImportState = with(currentKoinScope()) {
    produceOtpMigrationImportState(
        args = args,
        otpMigrationService = get(),
        getCiphers = get(),
        commitImportPlan = get(),
        changeCipherTotpById = get(),
        confirmationRouteFactory = get(),
    )
}

@Composable
fun produceOtpMigrationImportState(
    args: OtpMigrationImportRoute.Args,
    otpMigrationService: OtpMigrationService,
    getCiphers: GetCiphers,
    commitImportPlan: CommitImportPlan,
    changeCipherTotpById: ChangeCipherTotpById,
    confirmationRouteFactory: ConfirmationRouteFactory,
): OtpMigrationImportState = produceScreenState(
    key = "otp_migration_import",
    initial = OtpMigrationImportState(),
    args = arrayOf(
        args,
        otpMigrationService,
        getCiphers,
        commitImportPlan,
        changeCipherTotpById,
        confirmationRouteFactory,
    ),
) {
    val untitled = translate(Res.string.untitled)
    val writer = OtpMigrationWriter(
        accountId = args.accountId,
        untitled = untitled,
        commitImportPlan = commitImportPlan,
        changeCipherTotpById = changeCipherTotpById,
    )
    otpMigrationImportStateProducer(
        initialCode = args.initialScan?.take(),
        otpMigrationService = otpMigrationService,
        getCiphers = getCiphers,
        writer = writer,
        confirmationRouteFactory = confirmationRouteFactory,
        untitled = untitled,
    )
}

/**
 * What the screen holds. Secrets stay in memory: nothing
 * here is a persisted screen field.
 */
private class OtpMigrationSinks {
    val collection = MutableStateFlow(OtpMigrationCollection())

    val choices = MutableStateFlow(OtpMigrationChoices())

    val importing = MutableStateFlow(false)

    private val keysBySecret = mutableMapOf<String, String>()

    /** A list key that doesn't reveal the secret. */
    fun keyOf(entry: OtpMigrationEntry) = keysBySecret
        .getOrPut(entry.secret) { "otp.${keysBySecret.size}" }

    fun setTarget(entry: OtpMigrationEntry, target: OtpMigrationTarget) {
        choices.update { it.setTarget(entry.secret, target) }
    }

    fun setIncluded(entry: OtpMigrationEntry, included: Boolean) {
        choices.update { it.setIncluded(entry.secret, included) }
    }

    /** Drops the imported accounts and their choices. */
    fun remove(secrets: Set<String>) {
        collection.update { it.remove(secrets) }
        choices.update { it.remove(secrets) }
    }
}

private fun RememberStateFlowScope.otpMigrationImportStateProducer(
    initialCode: String?,
    otpMigrationService: OtpMigrationService,
    getCiphers: GetCiphers,
    writer: OtpMigrationWriter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    untitled: String,
): Flow<OtpMigrationImportState> {
    val sinks = OtpMigrationSinks()
    val copyText = copier()
    val vaultFlow = getCiphers()
        .map(OtpMigrationVault::of)
        .shareIn(screenScope, SharingStarted.Eagerly, replay = 1)

    val onScanned: (String) -> Unit = { text ->
        addOtpMigrationCode(
            text = text,
            otpMigrationService = otpMigrationService,
            sinks = sinks,
        )
    }
    initialCode?.let(onScanned)
    val onPasteLink: () -> Unit = {
        askOtpMigrationLink(
            confirmationRouteFactory = confirmationRouteFactory,
            onLink = onScanned,
        )
    }
    return combine(
        sinks.collection,
        sinks.choices,
        vaultFlow,
        sinks.importing,
    ) { collection, choices, vault, importing ->
        val items = collection.entries.map { entry ->
            otpMigrationItem(
                entry = entry,
                choices = choices,
                vault = vault,
                sinks = sinks,
                untitled = untitled,
            )
        }
        val commit = OtpMigrationCommit.of(
            entries = collection.entries,
            choices = choices,
            vault = vault,
        )
        OtpMigrationImportState(
            items = items,
            batches = collection.incompleteBatches.map { it.toProgress() },
            summary = commit.toSummary(),
            copyText = copyText,
            onScanned = onScanned,
            onPasteLink = onPasteLink,
            isImporting = importing,
            onImport = if (commit.count > 0 && !importing) {
                {
                    chooseImportDestination(writer.commitImportPlan, writer.accountId, commit.create.isNotEmpty()) {
                        importOtpMigration(sinks, vaultFlow, writer, confirmationRouteFactory, it)
                    }
                }
            } else {
                null
            },
        )
    }
}

private fun RememberStateFlowScope.otpMigrationItem(
    entry: OtpMigrationEntry,
    choices: OtpMigrationChoices,
    vault: OtpMigrationVault,
    sinks: OtpMigrationSinks,
    untitled: String,
): OtpMigrationImportState.Item {
    val resolved = vault.resolve(choices.targets[entry.secret])
    val target = when (resolved) {
        OtpMigrationResolvedTarget.New -> OtpMigrationImportState.Target.New
        is OtpMigrationResolvedTarget.Existing -> OtpMigrationImportState.Target.Existing(
            name = resolved.cipher.name,
        )
    }
    val included = vault.isIncluded(entry, choices)
    val actions = buildContextItems {
        this += FlatItemAction(
            leading = icon(Icons.Outlined.Add),
            title = Res.string.otp_migration_target_new.wrap(),
            selected = target == OtpMigrationImportState.Target.New,
            onClick = {
                sinks.setTarget(entry, OtpMigrationTarget.New)
            },
        )
        this += FlatItemAction(
            leading = icon(Icons.Outlined.Link),
            title = Res.string.otp_migration_target_existing_action.wrap(),
            selected = target is OtpMigrationImportState.Target.Existing,
            onClick = {
                pickOtpMigrationTarget(entry, sinks)
            },
        )
    }
    val title = entry.title ?: untitled
    return OtpMigrationImportState.Item(
        key = sinks.keyOf(entry),
        title = title,
        text = entry.text,
        icon = VaultItemIcon.TextIcon.short(title),
        accent = generateAccentColors(title),
        totpToken = entry.token,
        target = target,
        included = included,
        onIncludedChange = { value ->
            sinks.setIncluded(entry, value)
        },
        inVault = vault.ciphersBySecret[entry.secret]?.name,
        replaces = included && resolved is OtpMigrationResolvedTarget.Existing &&
            resolved.replaces(entry),
        actions = actions,
    )
}

/**
 * Adds the accounts of a scanned QR code or a pasted link.
 */
private fun RememberStateFlowScope.addOtpMigrationCode(
    text: String,
    otpMigrationService: OtpMigrationService,
    sinks: OtpMigrationSinks,
) {
    val uri = text.trim()
    val batch = otpMigrationService.handler(uri)
        ?.parse(uri)
        ?.getOrNull()
    var addedCount = 0
    if (batch != null) {
        sinks.collection.update { collection ->
            val result = collection.add(batch)
            addedCount = result.addedCount
            result.collection
        }
    }
    screenScope.launch {
        val msg = when {
            batch == null -> ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = translate(
                    Res.string.otp_migration_error_not_export,
                    translate(Res.string.import_source_google_authenticator_title),
                ),
            )

            batch.unsupportedCount > 0 -> ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = translate(
                    Res.plurals.otp_migration_unsupported,
                    batch.unsupportedCount,
                    batch.unsupportedCount,
                ),
            )

            addedCount == 0 -> ToastMessage(
                type = ToastMessage.Type.INFO,
                title = translate(Res.string.otp_migration_already_added),
            )

            else -> null
        }
        msg?.let { message(it) }
    }
}

private fun RememberStateFlowScope.askOtpMigrationLink(
    confirmationRouteFactory: ConfirmationRouteFactory,
    onLink: (String) -> Unit,
) {
    screenScope.launch {
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            item = ConfirmationRoute.Args.Item.StringItem(
                key = "link",
                title = translate(Res.string.otp_migration_paste_link),
                hint = translate(Res.string.otp_migration_paste_link_hint),
                type = ConfirmationRoute.Args.Item.StringItem.Type.Token,
                canBeEmpty = false,
                ephemeral = true,
            ),
            title = translate(Res.string.otp_migration_paste_link),
            onSuccess = onLink,
        )
        navigate(intent)
    }
}

private fun RememberStateFlowScope.pickOtpMigrationTarget(
    entry: OtpMigrationEntry,
    sinks: OtpMigrationSinks,
) {
    // An item holds one one-time password, so the items picked
    // for the other accounts are not offered again.
    // Left-out accounts don't hold on to their items.
    val choices = sinks.choices.value
    val excludedCipherIds = choices.targets
        .asSequence()
        .filter { it.key != entry.secret && choices.included[it.key] != false }
        .mapNotNull { (it.value as? OtpMigrationTarget.Existing)?.cipherId }
        .toSet()
    val route = registerRouteResultReceiver(
        route = OtpMigrationTargetPickerRoute(
            args = OtpMigrationTargetPickerRoute.Args(
                issuer = entry.issuer,
                name = entry.name,
                excludedCipherIds = excludedCipherIds,
            ),
        ),
    ) { result ->
        if (result is OtpMigrationTargetPickerResult.Confirm) {
            sinks.setTarget(entry, OtpMigrationTarget.Existing(result.cipherId))
        }
    }
    navigate(NavigationIntent.NavigateToRoute(route))
}

private fun RememberStateFlowScope.importOtpMigration(
    sinks: OtpMigrationSinks,
    vaultFlow: Flow<OtpMigrationVault>,
    writer: OtpMigrationWriter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    collectionId: String?,
) {
    if (!sinks.importing.compareAndSet(expect = false, update = true)) {
        return
    }
    screenScope.launch {
        val commit = OtpMigrationCommit.of(
            entries = sinks.collection.value.entries,
            choices = sinks.choices.value,
            vault = vaultFlow.first(),
        )
        val confirmed = commit.count > 0 && confirmOtpMigrationCommit(
            commit = commit,
            confirmationRouteFactory = confirmationRouteFactory,
        )
        if (!confirmed) {
            sinks.importing.value = false
            return@launch
        }
        // The writes outlive the screen: a screen closed
        // mid-import must not leave half of it undone.
        appScope.launch {
            val result = writer.write(commit, collectionId)
            // Imported accounts leave the list; whatever failed
            // stays, so it can be imported again.
            sinks.remove(result.imported)
            sinks.importing.value = false
            showOtpMigrationResult(result)
            if (result.error == null && sinks.collection.value.entries.isEmpty()) {
                navigatePopSelf()
            }
        }
    }
}

private suspend fun RememberStateFlowScope.confirmOtpMigrationCommit(
    commit: OtpMigrationCommit,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Boolean {
    suspend fun line(res: PluralStringResource, count: Int) = count
        .takeIf { it > 0 }
        ?.let { translate(res, it, it) }

    val text = listOfNotNull(
        line(Res.plurals.otp_migration_summary_create, commit.create.size),
        line(Res.plurals.otp_migration_summary_update, commit.update.size),
        line(Res.plurals.otp_migration_summary_replace, commit.replaceCount),
    ).joinToString(separator = "\n")
    val result = awaitConfirmation(
        confirmationRouteFactory = confirmationRouteFactory,
        args = ConfirmationRoute.Args(
            icon = icon(Icons.Outlined.SystemUpdateAlt),
            title = translate(Res.string.otp_migration_confirm_title),
            message = text,
        ),
    )
    return result is ConfirmationResult.Confirm
}

private suspend fun RememberStateFlowScope.showOtpMigrationResult(
    result: OtpMigrationWriter.Result,
) {
    val count = result.imported.size
    if (count > 0) {
        val msg = ToastMessage(
            type = ToastMessage.Type.SUCCESS,
            title = translate(Res.string.import_success_title),
            text = translate(Res.plurals.otp_migration_success_text, count, count),
        )
        message(msg)
    }
    result.error?.let { error ->
        val msg = ToastMessage(
            type = ToastMessage.Type.ERROR,
            title = translate(error),
        )
        message(msg)
    }
}

/**
 * Writes an import: adds the one-time passwords to the existing items,
 * then creates the new items. Each part succeeds or fails on its own.
 */
private class OtpMigrationWriter(
    val accountId: AccountId,
    private val untitled: String,
    val commitImportPlan: CommitImportPlan,
    private val changeCipherTotpById: ChangeCipherTotpById,
) {
    data class Result(
        /** The secrets of the accounts that have been written. */
        val imported: Set<String>,
        val error: StringResource?,
    )

    suspend fun write(
        commit: OtpMigrationCommit,
        collectionId: String?,
    ): Result {
        val imported = mutableSetOf<String>()
        var error: StringResource? = null
        if (commit.update.isNotEmpty()) {
            val written = runCatchingNonFatal { update(commit.update) }
                .getOrDefault(emptyList())
            written.mapTo(imported) { it.secret }
            if (written.size < commit.update.size) {
                error = Res.string.otp_migration_error_update_partial
            }
        }
        if (commit.create.isNotEmpty()) {
            runCatchingNonFatal { create(commit.create, collectionId) }
                .onSuccess { commit.create.mapTo(imported) { it.secret } }
                .onFailure { e -> error = error ?: e.commitErrorRes() }
        }
        return Result(
            imported = imported,
            error = error,
        )
    }

    /**
     * Adds the accounts to the items that still hold what the user saw
     * when confirming. Returns the accounts the items now hold.
     */
    private suspend fun update(
        update: Map<String, OtpMigrationCommit.Update>,
    ): List<OtpMigrationEntry> {
        val request = update.mapValues { (_, it) ->
            ChangeCipherTotpById.Request(
                expectedTotp = it.expectedTotp,
                totp = it.entry.uri,
            )
        }
        val applied = changeCipherTotpById(request).bind()
        return update
            .filterKeys { it in applied }
            .map { it.value.entry }
    }

    private suspend fun create(entries: List<OtpMigrationEntry>, collectionId: String?) {
        val plan = otpMigrationImportPlan(
            entries = entries,
            now = Clock.System.now(),
        )
        val request = CommitImportPlanRequest(
            plan = plan,
            accountId = accountId,
            untitledTitle = untitled,
            attachments = null,
            collectionId = collectionId,
        )
        commitImportPlan(request).bind()
    }
}
