package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.common.service.browser.WebAvatar
import com.artemchep.keyguard.common.service.browser.WebReceipt
import com.artemchep.keyguard.common.service.browser.WebSelection
import com.artemchep.keyguard.common.service.browser.WebShare
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.common.service.browser.webShare
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.iconKey
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.home.vault.screen.showAccessDialog
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import kotlinx.coroutines.launch
import org.koin.core.scope.Scope

class WebShareIcon internal constructor(
    avatar: WebAvatar,
    title: String,
) {
    val key = avatar.icon.iconKey()
    val initials = VaultItemIcon.TextIcon.short(title).text
    val accentLightArgb = avatar.accentLight.argb
    val accentDarkArgb = avatar.accentDark.argb
    val reprompt = avatar.reprompt
}

class WebShareRow(
    val index: String,
    val label: String,
    val labelPreview: String?,
    val detail: String,
    val sizeLabel: String?,
    val typeIcon: String?,
    val icon: WebShareIcon?,
)

class WebShareReceipt internal constructor(receipt: WebReceipt) {
    val fields = receipt.fields
    val files = receipt.files
    val size = receipt.size
    val closeAfterSeconds = WebReceipt.CLOSE_AFTER_SECONDS
}

class WebShareSnapshot internal constructor(
    view: WebView,
    val revision: Int,
) {
    val stage = view.stage.name
    val title = view.title
    val step = view.step
    val steps = view.steps
    val account = view.item?.detail
    val typeIcon = view.item?.type?.name
    val icon = view.item?.avatar?.let { WebShareIcon(it, title) }
    val selected = view.selected.map { it.toString() }
    val canGoBack = view.back != null
    val connected = view.connected
    val progress = view.progress
    val receipt = view.receipt?.let(::WebShareReceipt)
    val finished = view.finished
    private val source = view.rows

    // Keep the limits without retaining the prompt callback and its submitted answer.
    private val summarize = view.summary
    val rows = source.mapIndexed { index, row ->
        WebShareRow(
            index.toString(),
            row.label,
            row.labelPreview,
            row.detail,
            row.sizeLabel,
            row.type?.name,
            row.avatar?.let { WebShareIcon(it, row.label) },
        )
    }

    fun summary(indices: List<String>): WebShareSummary = WebShareSummary(summarize(indices.map { source[it.toInt()] }))
}

class WebShareSummary internal constructor(selection: WebSelection) {
    val maxFields = selection.maxFields
    val maxFiles = selection.maxFiles
    val sizeLimit = selection.sizeLimit
    val files = selection.files
    val fields = selection.fields
    val size = selection.size
    val tooMany = selection.tooMany
    val canReview = selection.canReview
    val overEstimate = selection.overEstimate
}

class WebShareSession internal constructor(
    private val context: CoreContext,
    private val itemId: String?,
    private val interceptor: (Scope) -> (NavigationIntent) -> Boolean,
) {
    private class Actions(
        val owner: WebShare,
        val view: WebView,
        val revision: Int,
    )

    private val session = DetailSession<WebShareSnapshot, Actions>()

    fun observe(
        onChange: (WebShareSnapshot) -> Unit,
        onSeconds: (Int) -> Unit,
        onClose: () -> Unit,
    ): KeyguardCancellable = session.observe(onChange, onClose) { publish, finish ->
        val tick = session.gated(onSeconds)
        context.launchSessionObserver(onLocked = finish) { vault ->
            val owner = vault.sessionKoin.webShare(this, itemId)
            // Ticks do not rebuild the row list or change the current prompt's identity.
            launch { owner.seconds.collectOnMain(tick) }
            var revision = 0
            owner.state.collect { view ->
                revision++
                val snapshot = WebShareSnapshot(view, revision)
                context.publishOnMain {
                    if (owner.state.value !== view) return@publishOnMain
                    publish(snapshot, Actions(owner, view, revision))
                    view.unlock?.showAccessDialog { interceptor(vault.sessionKoin)(it) }
                }
            }
        }
    }

    fun submit(
        revision: Int,
        value: String,
        selection: List<String>,
    ) = session.withActions {
        if (it.revision == revision) it.view.submit(value, selection.map(String::toInt))
    }

    fun back(revision: Int) = session.withActions {
        if (it.revision == revision) it.view.back?.invoke()
    }

    fun cancel() = session.withActions { it.owner.cancel() }

    fun close() = session.close()
}
