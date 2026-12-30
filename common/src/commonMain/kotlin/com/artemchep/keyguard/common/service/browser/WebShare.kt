package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.sharing.ShareError
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareViolation
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.feature.sharing.WebTransfer
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.KtorRelayDialer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import kotlin.time.Clock
import kotlin.time.TimeSource

fun Scope.webShare(
    scope: CoroutineScope,
    itemId: String?,
    onConfirmed: suspend () -> Unit = {},
) = WebShare(
    scope,
    itemId,
    get(),
    PhoneShareChannel(KtorRelayDialer(get(named("curl")), KeyguardRelayDefaults.endpoint(null, null)), get()),
    WebShareVault(get(), get(), get(), get(), get<GetAppIcons>()(), get<GetWebsiteIcons>()()),
    onConfirmed,
)

enum class WebStage {
    LOADING,
    SCAN,
    CODE,
    CONFIRM,
    PICK,
    UNLOCK,
    SELECT,
    REVIEW,
    PREPARING,
    SENDING,
    RECEIVED,
    CANCELED,
    FAILED,
    UNCERTAIN,
}

class WebRow(
    val label: String,
    val detail: String,
    val bytes: Long? = null,
    val type: DSecret.Type? = null,
    val avatar: WebAvatar? = null,
) {
    val sizeLabel = bytes?.let(::humanReadableByteCountBin)
    val labelPreview = if (type == null && bytes == null) shareFieldNamePreview(label) else null
}

/** Only aggregates survive delivery. Size includes the manifest and the actual file contents. */
class WebReceipt(
    val fields: Int,
    val files: Int,
    val bytes: Long,
) {
    val size = humanReadableByteCountBin(bytes)

    companion object {
        const val CLOSE_AFTER_SECONDS = 10
    }
}

class WebView(
    val stage: WebStage,
    val title: String = "",
    val rows: List<WebRow> = emptyList(),
    val progress: Int = 0,
    val receipt: WebReceipt? = null,
    val summary: (List<WebRow>) -> WebSelection = { WebSelection(it) },
    val item: WebRow? = null,
    val selected: Set<Int> = emptySet(),
    val itemFirst: Boolean = false,
    val connected: Boolean = false,
    val back: (() -> Unit)? = null,
    val unlock: ShareUnlock? = null,
    private val answer: (String, List<Int>) -> Unit = { _, _ -> },
) {
    init {
        require((stage == WebStage.RECEIVED) == (receipt != null))
    }

    val steps = if (itemFirst) 2 else 3
    val step = when (stage) {
        WebStage.PICK -> 1
        WebStage.UNLOCK, WebStage.SELECT -> steps - 1
        WebStage.REVIEW -> steps
        else -> 0
    }

    fun submit(
        value: String = "",
        indices: List<Int> = emptyList(),
    ) = answer(value, indices)

    val finished get() = stage in listOf(WebStage.RECEIVED, WebStage.CANCELED, WebStage.FAILED, WebStage.UNCERTAIN)
}

private sealed interface WebDecision {
    data object Back : WebDecision

    class Submit(
        val text: String,
        val indices: List<Int>,
    ) : WebDecision
}

/** Indices belong to one immutable catalog. Going back to the picker drops the entire draft. */
private class WebDraft(
    val item: WebItem,
    val parts: List<WebPart>,
) {
    var selected = emptySet<Int>()

    fun selection() = parts.filterIndexed { index, _ -> index in selected }
}

private fun WebItem.row() = WebRow(name, account, type = type, avatar = avatar)

/** A one-shot transfer. Each view can answer only its own pending decision. */
class WebShare internal constructor(
    scope: CoroutineScope,
    private val itemId: String?,
    private val session: GetVaultSession,
    private val channel: PhoneShareChannel,
    private val vault: WebShareVault,
    private val onConfirmed: suspend () -> Unit = {},
) {
    private val mutable = MutableStateFlow(WebView(WebStage.LOADING))
    val state = mutable.asStateFlow()
    private val owner = session.valueOrNull as? MasterSession.Key
    private var released = false

    // A clock tick must never replace a prompt or invalidate its answer.
    private val remaining = MutableStateFlow(0)
    val seconds = remaining.asStateFlow()
    private var deadline: WebDeadline? = null

    private val chooser = Chooser()
    private val work = scope.launch(Dispatchers.Main.immediate) {
        runCatchingUnlessCancelled {
            try {
                run()
            } catch (_: TimeoutCancellationException) {
                error("Web transfer timed out")
            }
        }
        if (!mutable.value.finished) {
            // Only the acknowledged Finish below can publish a successful receipt.
            mutable.value = WebView(if (released) WebStage.UNCERTAIN else WebStage.FAILED)
        }
    }

    internal suspend fun awaitCompletion() = work.join()

    fun cancel() {
        work.cancel()
        if (!mutable.value.finished) mutable.value = WebView(if (released) WebStage.UNCERTAIN else WebStage.CANCELED)
    }

    private suspend fun run() = coroutineScope {
        val key = checkNotNull(owner)
        val lock = launch {
            key.session.active.first { !it }
            error("Vault locked")
        }
        try {
            if (itemId == null) {
                connect(null)
            } else {
                val item = vault.item(itemId)
                withItem(item) { draft -> connect(draft) }
            }
        } finally {
            remaining.value = 0
            lock.cancel()
        }
    }

    private suspend fun connect(initial: WebDraft?) = coroutineScope {
        val raw = chooser.scan(initial)
        mutable.value = WebView(WebStage.LOADING)
        val now = Clock.System.now().toEpochMilliseconds()
        val invite = ShareInvite.parse(raw, now, ShareProfile.Web)
        try {
            deadline = WebDeadline(invite.expires - now)
            val timer = launch {
                while (true) {
                    delay(TICK_MS)
                    checkActive()
                    if (mutable.value.connected) remaining.value = checkNotNull(deadline).seconds()
                }
            }
            try {
                channel.connect(invite) { peer, digits -> exchange(peer, digits, initial) }
            } finally {
                timer.cancel()
            }
        } finally {
            invite.secret.fill(0)
        }
    }

    private suspend fun exchange(
        peer: SharePeer,
        digits: String,
        initial: WebDraft?,
    ) {
        mutable.value = WebView(WebStage.CODE, digits)
        peer.awaitVerification()
        prompt(WebStage.CONFIRM, digits)
        // Keep the verified connection alive while choosing. Only review can authorize a send.
        mutable.value = WebView(WebStage.LOADING)
        onConfirmed()
        checkActive()
        val window = WebDeadline(WebTransfer.TIMEOUT_MS)
        deadline = window
        peer.write(ShareMessage.Ready)
        remaining.value = window.seconds()
        val limits = checkNotNull(peer.agreement.limits)
        if (initial != null) {
            val selected = checkNotNull(chooser.review(initial, limits))
            send(peer, initial, selected, limits)
        } else {
            pick(peer, limits)
        }
    }

    private suspend fun pick(
        peer: SharePeer,
        limits: WebLimits,
    ) {
        while (true) {
            val items = vault.items()
            check(items.isNotEmpty())
            val rows = withContext(Dispatchers.Default) { items.map { it.row() } }
            val pick = prompt(WebStage.PICK, rows = rows, connected = true) as WebDecision.Submit
            val item = items[pick.indices.single()]
            val sent = withItem(item) { draft ->
                val selected = chooser.review(draft, limits) ?: return@withItem null
                send(peer, draft, selected, limits)
            }
            if (sent != null) return
        }
    }

    // The watcher covers unlock, selection, review and release. It cannot outlive a re-pick.
    private suspend fun <T> withItem(
        item: WebItem,
        block: suspend (WebDraft) -> T,
    ): T? = coroutineScope {
        val watch = launch { vault.watch(item) }
        try {
            if (item.reprompt && !chooser.unlock(item)) {
                if (itemId != null) mutable.value = WebView(WebStage.CANCELED)
                return@coroutineScope null
            }
            // Re-read the exact revision and protection setting after verification.
            val cipher = vault.current(item)
            val parts = WebCatalog().build(cipher)
            check(parts.isNotEmpty())
            block(WebDraft(item, parts))
        } finally {
            watch.cancel()
        }
    }

    private suspend fun send(
        peer: SharePeer,
        draft: WebDraft,
        selected: List<WebPart>,
        limits: WebLimits,
    ) {
        val files = selected.count { it.file != null }
        if (files > limits.files || selected.size - files > limits.fields) {
            throw ShareViolation(ShareError.LIMIT_EXCEEDED)
        }
        remaining.value = 0
        mutable.value = WebView(WebStage.LOADING)
        vault.validate(draft.item, draft.parts)
        checkActive()
        deadline = WebDeadline(WebTransfer.TIMEOUT_MS)
        mutable.value = WebView(WebStage.PREPARING)
        peer.write(ShareMessage.Preparing)
        vault.withPayload(draft.item, selected, ::checkActive, limits, peer.agreement.typedFields) {
                metadata,
                attachments,
            ->
            vault.validate(draft.item, draft.parts)
            checkActive()
            mutable.value = WebView(WebStage.SENDING)
            WebTransfer(limits).send(
                metadata,
                attachments,
                write = { bytes, ack ->
                    checkActive()
                    released = true
                    peer.send(bytes, ack)
                },
                progress = { sent, total ->
                    mutable.value = WebView(WebStage.SENDING, progress = (sent.toLong() * PERCENT / total).toInt())
                },
            )
            mutable.value = WebView(
                WebStage.RECEIVED,
                receipt = WebReceipt(
                    fields = selected.size - files,
                    files = attachments.size,
                    bytes = metadata.size.toLong() + attachments.sumOf { it.size },
                ),
            )
        }
    }

    private suspend fun prompt(
        stage: WebStage,
        title: String = "",
        rows: List<WebRow> = emptyList(),
        limits: WebLimits = WebLimits.local,
        item: WebRow? = null,
        selected: Set<Int> = emptySet(),
        connected: Boolean = false,
        canBack: Boolean = false,
    ): WebDecision {
        checkActive()
        val result = CompletableDeferred<WebDecision>()
        mutable.value = WebView(
            stage,
            title,
            rows,
            summary = { WebSelection(it, limits) },
            item = item,
            selected = selected,
            itemFirst = itemId != null,
            connected = connected,
            back = if (canBack) ({ result.complete(WebDecision.Back) }) else null,
        ) { text, indices ->
            result.complete(WebDecision.Submit(text, indices.toList()))
        }
        val decision = try {
            result.await()
        } finally {
            result.cancel()
        }
        checkActive()
        return decision
    }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        check(session.valueOrNull === owner && owner?.session?.active?.value == true)
        check(deadline?.expired() != true)
    }

    /** Back and Submit resolve the same prompt. Only a completed review can release a selection. */
    private inner class Chooser {
        suspend fun scan(initial: WebDraft?): String {
            while (true) {
                if (initial != null) check(select(initial, WebLimits.local, connected = false))
                val decision = prompt(
                    WebStage.SCAN,
                    title = initial?.item?.name.orEmpty(),
                    item = initial?.item?.row(),
                    canBack = initial != null,
                )
                when (decision) {
                    WebDecision.Back -> continue
                    is WebDecision.Submit -> return decision.text
                }
            }
        }

        suspend fun unlock(item: WebItem): Boolean {
            checkActive()
            val unlock = ShareUnlock()
            mutable.value = WebView(
                WebStage.UNLOCK,
                item.name,
                item = item.row(),
                itemFirst = itemId != null,
                connected = itemId == null,
                back = if (itemId == null) unlock::dismiss else null,
                unlock = unlock,
            )
            val allowed = unlock.await()
            checkActive()
            return allowed
        }

        private suspend fun select(
            draft: WebDraft,
            limits: WebLimits,
            connected: Boolean,
        ): Boolean {
            val rows = draft.parts.map { it.row() }
            val decision = prompt(
                WebStage.SELECT,
                draft.item.name,
                rows,
                limits,
                item = draft.item.row(),
                selected = draft.selected,
                connected = connected,
                canBack = itemId == null,
            )
            if (decision !is WebDecision.Submit) return false
            val indices = decision.indices.toSet()
            require(WebSelection(indices.map(rows::get), limits).canReview)
            draft.selected = indices
            return true
        }

        /** Only the item shortcut can arrive with a selection, made before limits were negotiated. */
        suspend fun review(
            draft: WebDraft,
            limits: WebLimits,
        ): List<WebPart>? {
            var edit = !WebSelection(draft.selection().map { it.row() }, limits).canReview
            while (true) {
                if (edit && !select(draft, limits, connected = true)) return null
                val selected = draft.selection()
                val answer = prompt(
                    WebStage.REVIEW,
                    draft.item.name,
                    selected.map { it.row() },
                    limits,
                    item = draft.item.row(),
                    connected = true,
                    canBack = true,
                )
                if (answer is WebDecision.Submit) return selected
                edit = true
            }
        }

        private fun WebPart.row() = WebRow(
            label,
            if (concealed) "••••••" else value.take(PREVIEW_LENGTH),
            file?.size,
        )
    }

    private companion object {
        const val TICK_MS = 500L
        const val PERCENT = 100L
        const val PREVIEW_LENGTH = 120
    }
}

internal class WebDeadline(private val duration: Long) {
    private val start = Clock.System.now()
    private val mark = TimeSource.Monotonic.markNow()

    private fun left() = duration - maxOf(mark.elapsedNow(), Clock.System.now() - start).inWholeMilliseconds

    fun expired() = left() <= 0L

    fun seconds() = ((left().coerceAtLeast(0) + SECOND_MS - 1) / SECOND_MS).toInt()

    private companion object {
        const val SECOND_MS = 1_000L
    }
}
