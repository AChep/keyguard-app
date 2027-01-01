package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.common.service.browser.ItemReceive
import com.artemchep.keyguard.common.service.browser.ItemReceiveReview
import com.artemchep.keyguard.common.service.browser.ReceiveState
import com.artemchep.keyguard.common.service.browser.beginReview
import com.artemchep.keyguard.common.service.browser.itemReceive
import com.artemchep.keyguard.util.io.toNSData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSData

class ItemReceiveField internal constructor(
    val index: Int,
    val label: String,
    val labelPreview: String?,
    val revealed: String?,
)

class ItemReceiveFile internal constructor(
    val index: Int,
    val name: String,
    val size: String,
)

class ItemReceiveSnapshot internal constructor(
    view: ReceiveState,
    val canSave: Boolean,
) {
    val stage = view.stage.name
    val invitation = view.invitation
    val progress = view.progress ?: -1
    val fields = view.fields.mapIndexed { index, field ->
        ItemReceiveField(index, field.label, field.labelPreview, field.revealed)
    }
    val files = view.files.mapIndexed { index, file -> ItemReceiveFile(index, file.name, file.size) }
}

class ItemReceiveSession internal constructor(private val context: CoreContext) {
    private val session = DetailSession<ItemReceiveSnapshot, ItemReceive>()

    fun observe(
        onChange: (ItemReceiveSnapshot) -> Unit,
        onSeconds: (Int) -> Unit,
        onClose: () -> Unit,
    ): KeyguardCancellable = session.observe(onChange, onClose) { publish, finish ->
        val tick = session.gated(onSeconds)
        context.launchSingleSessionObserver(onLocked = finish) { vault ->
            withContext(Dispatchers.Main.immediate) {
                val owner = vault.sessionKoin.itemReceive(this)
                try {
                    launch { owner.seconds.collect(tick) }
                    combine(owner.state, owner.canSave, ::ItemReceiveSnapshot).collect {
                        if (owner.saved) finish() else publish(it, owner)
                    }
                } finally {
                    owner.close()
                }
            }
        }
    }

    fun verify(digits: String) = session.withActions { it.verify(digits) }

    fun toggle(index: Int) = session.withActions { it.toggle(index) }

    fun copy(index: Int) = session.withActions { it.copy(index) }

    fun mask() = session.withActions { it.mask() }

    internal fun beginReview(): ItemReceiveReview? {
        var review: ItemReceiveReview? = null
        session.withActions { review = it.beginReview() }
        return review
    }

    /** Make a copy for the system exporter only after the user chooses Save. */
    fun attachment(index: Int): NSData? {
        var result: NSData? = null
        session.withActions { owner ->
            owner.attachment(index)?.let { bytes ->
                try {
                    result = bytes.toNSData()
                } finally {
                    bytes.fill(0)
                }
            }
        }
        return result
    }

    fun close() {
        session.withActions { it.close() }
        session.close()
    }
}
