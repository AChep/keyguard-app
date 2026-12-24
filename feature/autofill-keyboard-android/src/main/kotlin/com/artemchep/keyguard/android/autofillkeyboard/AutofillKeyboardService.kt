package com.artemchep.keyguard.android.autofillkeyboard

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.artemchep.keyguard.android.BaseApp
import com.artemchep.keyguard.android.autofill.launchAutofillPostFill
import com.artemchep.keyguard.android.util.applyAllowScreenshots
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.AddUriCipherRequest
import com.artemchep.keyguard.common.model.LockReason
import com.artemchep.keyguard.common.usecase.ClearVaultSession
import com.artemchep.keyguard.common.usecase.GetAllowScreenshots
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.Browsers
import com.artemchep.keyguard.di.KeyguardKoinOwner
import com.artemchep.keyguard.di.keyguardKoin
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEffect
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardSurface
import com.artemchep.keyguard.feature.autofillkeyboard.FieldDescriptorKind
import com.artemchep.keyguard.feature.autofillkeyboard.FieldRef
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.lock_reason_manually
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The fill keyboard: a panel that types vault values into the focused
 * field of another app. It has no letter keys.
 */
class AutofillKeyboardService :
    InputMethodService(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner,
    KeyguardKoinOwner {
    override val koin get() = keyguardKoin()

    private val lifecycleRegistry = LifecycleRegistry(this)

    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    override val viewModelStore = ViewModelStore()

    // Not immediate: a field that finishes and the next one that starts
    // in one go must not show the panel without a field in between.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val controller by lazy {
        val getVaultSession = koin.get<GetVaultSession>()
        AutofillKeyboardController(
            scope = scope,
            fillContextStore = koin.get(),
            carriedContextStore = koin.get(),
            selectionStores = getVaultSession.autofillKeyboardSelectionStores(),
            getVaultSession = getVaultSession,
            getMoveToNextField = koin.get(),
            getSwitchBack = koin.get(),
            getAppIcons = koin.get(),
            getWebsiteIcons = koin.get(),
            getTotpCode = koin.get(),
            urlBlockCheck = koin.get(),
            isAutofillServiceEnabled = {
                getSystemService<AutofillManager>()
                    ?.hasEnabledAutofillServices() == true
            },
        )
    }

    private var composeView: ComposeView? = null

    /** Changes on every input start and finish. A fill checks it before typing. */
    private var inputSessionId = 0L

    /** The input session the keyboard last tried to switch away from. */
    private var switchedAwayInputSessionId: Long? = null

    private val typing = AutofillKeyboardTyping(
        currentInputSessionId = { inputSessionId },
        currentConnection = { currentInputConnection },
        sendTabKey = { sendTab() },
    )

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED

        val imeWindow = requireNotNull(window.window)
        imeWindow.decorView.apply {
            setViewTreeLifecycleOwner(this@AutofillKeyboardService)
            setViewTreeSavedStateRegistryOwner(this@AutofillKeyboardService)
            setViewTreeViewModelStoreOwner(this@AutofillKeyboardService)
            // Refuse taps through an overlay that hides the panel.
            filterTouchesWhenObscured = true
        }

        koin.get<GetAllowScreenshots>()()
            .onEach(imeWindow::applyAllowScreenshots)
            .launchIn(scope)
        // One tap at a time, so that the effects after a fill wait for it.
        controller.effects
            .onEach { effects -> execute(effects) }
            .launchIn(scope)
    }

    override fun onCreateInputView(): View {
        // The system asks for a new view on a configuration change.
        composeView?.disposeComposition()
        val view = ComposeView(this).apply {
            filterTouchesWhenObscured = true
            setContent {
                AutofillKeyboardHost(
                    koinApplication = (application as BaseApp).koinApplication,
                    controller = controller,
                    window = window.window,
                )
            }
        }
        composeView = view
        return view
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val previousInputSessionId = inputSessionId
        inputSessionId += 1
        typing.onStartInput(
            previousInputSessionId = previousInputSessionId,
            inputSessionId = inputSessionId,
            packageName = attribute.packageName,
            textField = attribute.inputType != InputType.TYPE_NULL,
            restarting = restarting,
        )
        controller.onEditorStarted(
            editor = autofillKeyboardEditorOf(attribute, inputSessionId),
            surface = surfaceOf(attribute),
        )
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // A browser asks autofill when the panel shows, which may be long
        // after the input of a field that the page focused on load started.
        controller.onEditorShown(SystemClock.elapsedRealtime())
        // A panel without letters can't help in Keyguard's own fields or
        // on the lock screen. Try once per input, then offer a button.
        if (
            controller.surface != AutofillKeyboardSurface.Normal &&
            switchedAwayInputSessionId != inputSessionId
        ) {
            switchedAwayInputSessionId = inputSessionId
            switchToPreviousKeyboard()
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        typing.onUpdateSelection(
            oldSelEnd = oldSelEnd,
            newSelEnd = newSelEnd,
        )
    }

    override fun onFinishInput() {
        super.onFinishInput()
        inputSessionId += 1
        controller.onFinishInput()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        controller.onWindowShown()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        controller.onWindowHidden()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onDestroy() {
        composeView?.disposeComposition()
        composeView = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Runs the [effects] of one tap in order. Stops at a fill that typed
     * nothing: the effects after it belong to that fill.
     */
    private suspend fun execute(effects: List<AutofillKeyboardEffect>) {
        for (effect in effects) {
            when (effect) {
                is AutofillKeyboardEffect.TypeValue -> if (!typing.typeValue(effect, controller)) break
                AutofillKeyboardEffect.SwitchBack -> switchToPreviousKeyboard()

                AutofillKeyboardEffect.ShowInputMethodPicker -> showInputMethodPicker()
                AutofillKeyboardEffect.DeleteBackward -> deleteBackward()
                is AutofillKeyboardEffect.PerformEditorAction -> performEditorAction(effect.action)
                AutofillKeyboardEffect.Lock -> lock()
                is AutofillKeyboardEffect.RecordFill -> controller.selectionStore
                    ?.let { selectionStore -> recordFill(selectionStore, effect) }

                is AutofillKeyboardEffect.OpenScreen -> {
                    // Keeps the field's context for when the user
                    // comes back to it.
                    controller.onActivityOpened(effect.context)
                    startAutofillKeyboardActivity(effect)
                }
            }
        }
    }
}

private val OneTimeCodeField = FieldRef.BuiltIn(FieldDescriptorKind.OneTimeCode)

/**
 * Types the value of the [effect], read from the live vault now: the
 * field may have changed while the value loaded. Returns whether it typed
 * anything.
 */
private suspend fun AutofillKeyboardTyping.typeValue(
    effect: AutofillKeyboardEffect.TypeValue,
    controller: AutofillKeyboardController,
): Boolean = when (effect) {
    is AutofillKeyboardEffect.TypeField -> controller.loadFieldValue(effect.ref, effect.fieldRef)
        ?.let { value -> type(value, effect.inputSessionId) } == true

    is AutofillKeyboardEffect.TypeDigits -> controller.loadFieldValue(effect.ref, OneTimeCodeField)
        ?.let { code -> typeDigits(code, effect.inputSessionId) } == true
}

/** Opens the screen of Keyguard that the [effect] asks for. */
private fun Context.startAutofillKeyboardActivity(effect: AutofillKeyboardEffect.OpenScreen) {
    val args = autofillKeyboardActivityArgsOf(effect)
    val intent = AutofillKeyboardActivity.getIntent(this, args)
    startActivity(intent)
}

/**
 * On the first fill of the item in its context, records the use and
 * adds the context's app or website to the item, as autofill does.
 */
private fun KeyguardKoinOwner.recordFill(
    selectionStore: AutofillKeyboardSelectionStore,
    effect: AutofillKeyboardEffect.RecordFill,
) {
    val context = effect.context
    if (!selectionStore.markFilled(context.key, effect.ref)) {
        return
    }
    launchAutofillPostFill(
        // Not the service's scope: switching back after the password
        // fill destroys the service right away. The window scope reports
        // a failure without taking the app down.
        scope = koin.get<WindowCoroutineScope>(),
        getVaultSession = koin.get<GetVaultSession>(),
        historyRequest = AddCipherOpenedHistoryRequest(
            accountId = effect.ref.accountId,
            cipherId = effect.ref.cipherId,
        ),
        // Empty without an app or a website, e.g. for a pick from
        // Keyguard while the browser's website is unknown.
        uriRequest = AddUriCipherRequest(
            cipherId = effect.ref.cipherId,
            applicationId = context.packageName.takeUnless { it in Browsers },
            webDomain = context.webDomain,
            webScheme = context.webScheme,
            webView = context.webView,
        ),
        forceAddUri = selectionStore.forceAddUri(context.key, effect.ref),
    )
}

/** Locks the vault, as the app's Lock action does. */
private fun KeyguardKoinOwner.lock() {
    val clearVaultSession = koin.get<ClearVaultSession>()
    val reason = TextHolder.Res(Res.string.lock_reason_manually)
    // Not the service's scope: the lock must finish even if the keyboard
    // goes away.
    clearVaultSession(LockReason.LOCK, reason)
        .launchIn(koin.get<WindowCoroutineScope>())
}
