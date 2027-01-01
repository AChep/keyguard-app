package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.dragout.distinctDragOutFileNames
import com.artemchep.keyguard.common.service.dragout.dragOutFileName
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.sharing.ReceivedItem
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.WebTransfer
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.KtorRelayDialer
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copied_value
import com.artemchep.keyguard.res.item_receive_copy_error
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope

fun Scope.itemReceive(scope: CoroutineScope): ItemReceive {
    val clipboard = get<ClipboardService>()
    val messages = get<ShowMessage>()
    val relay = KtorRelayDialer(get(named("curl")), KeyguardRelayDefaults.endpoint(null, null))
    val channel = ItemReceiveChannel(relay, get())
    val canSave = combine(get<GetCanWrite>()(), get<GetAccounts>()()) { write, accounts ->
        write && accounts.isNotEmpty()
    }.stateIn(scope, SharingStarted.Eagerly, false)
    return ItemReceive(scope, get(), channel::receive, canSave = canSave) { text ->
        val copied = clipboard.trySetPrimaryClip(text, concealed = true)
        if (!copied || !clipboard.hasCopyNotification()) {
            scope.launch {
                val message = if (copied) {
                    ToastMessage(title = getString(Res.string.copied_value))
                } else {
                    ToastMessage(type = ToastMessage.Type.ERROR, title = getString(Res.string.item_receive_copy_error))
                }
                messages.copy(message)
            }
        }
    }
}

/** One screen and one unlocked vault own a single W1 session. All public actions are main-confined. */
class ItemReceive internal constructor(
    private val scope: CoroutineScope,
    private val session: GetVaultSession,
    receive: suspend (ItemReceive) -> Unit,
    val canSave: StateFlow<Boolean> = MutableStateFlow(false),
    private val copyValue: (String) -> Unit,
) : AutoCloseable {
    private val owner = session.valueOrNull as? MasterSession.Key
    private val mutable = MutableStateFlow(ReceiveState(ReceiveStage.CONNECTING))
    val state = mutable.asStateFlow()
    private val remaining = MutableStateFlow(0)
    val seconds = remaining.asStateFlow()
    private var deadline: WebDeadline? = WebDeadline(ShareInvite.SETUP_MS)
    private var verification: CompletableDeferred<String>? = null
    private var item: ReceivedItem? = null
    internal val review = MutableStateFlow<ItemReceiveReview?>(null)
    var saved = false
        internal set
    private var closed = false

    private val work = scope.launch(Dispatchers.Main.immediate) {
        try {
            runCatchingUnlessCancelled {
                coroutineScope {
                    check(isLive)
                    launch {
                        try {
                            combine(session(), checkNotNull(owner).session.active) { current, active ->
                                current === owner && active
                            }.first { !it }
                        } finally {
                            // Leaving the screen also cancels this watcher, independently of socket teardown.
                            clear()
                        }
                        error("Vault locked")
                    }
                    launch {
                        while (true) {
                            val transferDeadline = deadline ?: break
                            if (!isLive) {
                                clear()
                                error("Session expired")
                            }
                            remaining.value = transferDeadline.seconds()
                            delay(TICK_MS)
                        }
                    }
                    // A transport error during teardown cannot retract a verified, published delivery.
                    runCatchingUnlessCancelled { receive(this@ItemReceive) }
                    check(item != null && isLive)
                    // After delivery the screen owns the bytes until save, dismissal or lock.
                    awaitCancellation()
                }
            }
        } finally {
            clear()
        }
    }

    internal val isLive: Boolean
        get() = scope.isActive && !closed && deadline?.expired() != true &&
            owner?.session?.active?.value == true && session.valueOrNull === owner

    internal fun show(
        view: ReceiveState,
        selection: ReceivedItem? = null,
    ) {
        check(isLive)
        when (view.stage) {
            ReceiveStage.SCAN -> deadline = WebDeadline(ShareInvite.SETUP_MS)

            ReceiveStage.READY, ReceiveStage.PREPARING -> deadline = WebDeadline(WebTransfer.TIMEOUT_MS)

            ReceiveStage.RECEIVED -> {
                item = checkNotNull(selection)
                deadline = null
            }

            else -> Unit
        }
        remaining.value = deadline?.seconds() ?: 0
        mutable.value = view
    }

    internal suspend fun awaitCode(): String {
        val answer = CompletableDeferred<String>()
        verification = answer
        return try {
            show(ReceiveState(ReceiveStage.CODE))
            answer.await()
        } finally {
            verification = null
            answer.cancel()
        }
    }

    fun verify(digits: String) {
        if (isLive && BrowserPairingCode.isComplete(digits)) verification?.complete(digits)
    }

    internal fun deliver(selection: ReceivedItem) {
        check(item == null)
        val manifest = selection.manifest
        val safeNames = manifest.files.map { file ->
            // Deleting an invisible character could join two parts into a new extension.
            val name = buildString(file.name.length) {
                file.name.forEach { append(if (it.category == CharCategory.FORMAT) '_' else it) }
            }
            dragOutFileName(name)
        }
        val files = distinctDragOutFileNames(safeNames).mapIndexed { index, name ->
            ReceiveFile(name, humanReadableByteCountBin(manifest.files[index].size.toLong()))
        }
        val fields = manifest.fields.map { ReceiveField(it.label) }
        show(ReceiveState(ReceiveStage.RECEIVED, fields = fields, files = files), selection)
    }

    fun toggle(index: Int) {
        val field = current()?.manifest?.fields?.getOrNull(index) ?: return
        val view = state.value
        val fields = view.fields.toMutableList()
        fields[index] = ReceiveField(field.label, field.value.takeIf { fields[index].revealed == null })
        mutable.value = view.withFields(fields)
    }

    fun mask() {
        val view = state.value
        if (current() != null && view.fields.any { it.revealed != null }) {
            mutable.value = view.withFields(view.fields.map { ReceiveField(it.label) })
        }
    }

    fun copy(index: Int) {
        current()?.manifest?.fields?.getOrNull(index)?.let { copyValue(it.value) }
    }

    /** Only after an explicit Save. The caller owns this copy and wipes it once handed to the file writer. */
    fun attachment(index: Int): ByteArray? = current()?.files?.getOrNull(index)?.copyOf()

    internal fun current(): ReceivedItem? {
        if (!isLive) close()
        return item
    }

    override fun close() {
        work.cancel()
        clear()
    }

    private fun clear() {
        if (closed) return
        review.value?.revoke()
        closed = true
        mutable.value = ReceiveState(if (item == null) ReceiveStage.FAILED else ReceiveStage.CLEARED)
        remaining.value = 0
        item?.close()
        item = null
    }

    private companion object {
        const val TICK_MS = 500L
    }
}

private fun ReceiveState.withFields(fields: List<ReceiveField>) = ReceiveState(
    stage = ReceiveStage.RECEIVED,
    fields = fields,
    files = files,
)
