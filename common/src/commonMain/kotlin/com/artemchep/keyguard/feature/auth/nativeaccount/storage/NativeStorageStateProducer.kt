package com.artemchep.keyguard.feature.auth.nativeaccount.storage

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeStorageState
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentDownloadSettings
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeCacheEntry
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeStoredFile
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageDetails
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_kept_copy_title
import com.artemchep.keyguard.res.native_storage_automatic
import com.artemchep.keyguard.res.native_storage_cache
import com.artemchep.keyguard.res.native_storage_cache_used
import com.artemchep.keyguard.res.native_storage_clear
import com.artemchep.keyguard.res.native_storage_clear_file
import com.artemchep.keyguard.res.native_storage_clear_text
import com.artemchep.keyguard.res.native_storage_file
import com.artemchep.keyguard.res.native_storage_history
import com.artemchep.keyguard.res.native_storage_offline
import com.artemchep.keyguard.res.native_storage_original
import com.artemchep.keyguard.res.native_storage_skipped
import com.artemchep.keyguard.res.storage_files_plural
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope
import kotlin.time.Instant

private const val PAGE_SIZE = 100

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun produceNativeStorageState(accountId: String): NativeStorageState = with(currentKoinScope()) {
    val storage = get<NativeStorageUsage>()
    val people = get<NativeAccountPeople>()
    val blobs = get<NativeBlobStore>()
    val settings = get<NativeAttachmentDownloadSettings>()
    val confirmation = get<ConfirmationRouteFactory>()
    val dates = get<DateFormatter>()
    produceScreenState<NativeStorageState>(
        key = "native_storage:$accountId",
        args = arrayOf(accountId, storage, people, blobs, settings, confirmation, dates),
        initial = NativeStorageState.Loading,
    ) {
        val retry = MutableStateFlow(0)
        val busy = MutableStateFlow(false)
        val limit = MutableStateFlow(PAGE_SIZE)
        val choose = nativeDownloadChoices { settings.set(accountId, it) }
        val clear: (List<NativeStoredFile>) -> Unit = { files ->
            action {
                if (busy.compareAndSet(expect = false, update = true)) {
                    try {
                        confirmCacheClear(files, confirmation) { entries -> blobs.clearCache(accountId, entries) }
                    } finally {
                        busy.value = false
                    }
                }
            }
        }
        retry.flatMapLatest {
            combine(
                storage.details(accountId),
                people.thisDevice(accountId),
                limit,
                busy,
            ) { details, local, n, working ->
                if (details == null || local == null) return@combine NativeStorageState.Unavailable
                val actions = NativeStorageActions(
                    choose = choose.takeUnless { local.stopped },
                    clear = clear.takeUnless { local.stopped || local.belowMinimum || working },
                    more = { limit.update { it + PAGE_SIZE } },
                )
                nativeStorageContent(accountId, details, dates, actions, n, working)
            }.onStart { emit(NativeStorageState.Loading) }
                .catch { emit(NativeStorageState.Failed { retry.update { it + 1 } }) }
        }.flowOn(Dispatchers.Default)
    }
}

internal fun RememberStateFlowScope.nativeDownloadChoices(
    onAttachmentDownloadsChange: suspend (NativeAttachmentDownloads) -> Unit,
): (NativeAttachmentDownloads) -> Unit {
    // Finish the current transaction and keep only the latest pending choice, even on navigation away.
    val choices = Channel<NativeAttachmentDownloads>(Channel.CONFLATED)
    val choose: (NativeAttachmentDownloads) -> Unit = { choices.trySend(it) }
    screenScope.coroutineContext.job.invokeOnCompletion { choices.close() }
    appScope.launch {
        for (rule in choices) {
            runCatchingUnlessCancelled { onAttachmentDownloadsChange(rule) }.onFailure(::message)
        }
    }
    return choose
}

internal class NativeStorageActions(
    val choose: ((NativeAttachmentDownloads) -> Unit)?,
    val clear: ((List<NativeStoredFile>) -> Unit)?,
    val more: () -> Unit,
)

internal suspend fun RememberStateFlowScope.nativeStorageContent(
    accountId: String,
    details: NativeStorageDetails,
    dates: DateFormatter,
    actions: NativeStorageActions,
    limit: Int,
    busy: Boolean,
): NativeStorageState.Content {
    val cached = details.files.filter { it.cacheEntry != null }
    val files = details.files.sortedWith(compareByDescending<NativeStoredFile> { it.size }.thenBy { it.id })
    return NativeStorageState.Content(
        usage = nativeStorageState(details.usage),
        downloads = details.downloads,
        choose = actions.choose,
        cache = if (cached.isEmpty()) null else cacheSummary(cached),
        clear = actions.clear?.takeIf { cached.isNotEmpty() }?.let { clear -> { clear(cached) } },
        files = files.take(limit).map { file -> storedFile(accountId, file, dates, actions) },
        more = actions.more.takeIf { files.size > limit },
        busy = busy,
    )
}

private suspend fun RememberStateFlowScope.storedFile(
    accountId: String,
    file: NativeStoredFile,
    dates: DateFormatter,
    actions: NativeStorageActions,
): NativeStorageState.File {
    val attachment = file.attachment
    val size = nativeStorageSize(file.size)
    val reason = translate(file.reason.label)
    val used = file.usedAt?.takeIf { file.cacheEntry != null }?.let {
        translate(Res.string.native_storage_cache_used, dates.formatDateTime(Instant.fromEpochMilliseconds(it)))
    }
    val route = attachment?.let { VaultViewRoute(itemId = it.itemId, accountId = accountId) }
    val clear = actions.clear?.takeIf { file.cacheEntry != null }
    return NativeStorageState.File(
        id = file.id.toString(),
        title = attachment?.fileName ?: translate(Res.string.native_storage_file, shortId(file.id)),
        size = size,
        text = if (used == null) reason else translate(Res.string.generic_detail_pair, reason, used),
        item = attachment?.itemName ?: if (attachment == null) translate(Res.string.native_storage_history) else null,
        view = route?.let { { navigate(NavigationIntent.NavigateToRoute(it)) } },
        clear = clear?.let { remove -> { remove(listOf(file)) } },
    )
}

private val NativeStoredFile.Reason.label
    get() = when (this) {
        NativeStoredFile.Reason.Original -> Res.string.native_storage_original
        NativeStoredFile.Reason.Automatic -> Res.string.native_storage_automatic
        NativeStoredFile.Reason.Offline -> Res.string.native_storage_offline
        NativeStoredFile.Reason.Kept -> Res.string.native_kept_copy_title
        NativeStoredFile.Reason.Cache -> Res.string.native_storage_cache
        NativeStoredFile.Reason.Other -> Res.string.native_storage_history
    }

private suspend fun RememberStateFlowScope.cacheSummary(files: List<NativeStoredFile>): String = translate(
    Res.string.generic_detail_pair,
    translate(Res.plurals.storage_files_plural, files.size, files.size),
    nativeStorageSize(files.sumOf { it.size }),
)

internal suspend fun RememberStateFlowScope.confirmCacheClear(
    files: List<NativeStoredFile>,
    confirmation: ConfirmationRouteFactory,
    clear: suspend (Set<NativeCacheEntry>) -> Int,
) {
    val entries = files.mapNotNullTo(mutableSetOf()) { it.cacheEntry }
    if (entries.isEmpty()) return
    val label = if (files.size == 1) Res.string.native_storage_clear_file else Res.string.native_storage_clear
    val title = translate(label)
    val result = awaitConfirmation(
        confirmationRouteFactory = confirmation,
        args = ConfirmationRoute.Args(
            icon = icon(Icons.Outlined.CleaningServices),
            title = title,
            subtitle = files.singleOrNull()?.attachment?.fileName,
            message = translate(Res.string.native_storage_clear_text, cacheSummary(files)),
            confirmLabel = title,
        ),
    )
    if (result !is ConfirmationResult.Confirm) return
    runCatchingUnlessCancelled { clear(entries) }
        .onFailure(::message)
        .onSuccess { removed ->
            if (removed < entries.size) message(ToastMessage(title = translate(Res.string.native_storage_skipped)))
        }
}

/** Use the same units as download limits and keep the value together inside localized text. */
internal fun nativeStorageSize(bytes: Long): String {
    val size = humanReadableByteCountBin(bytes).replace(".0 ", " ").replace(' ', '\u00a0')
    return "\u2066$size\u2069"
}
