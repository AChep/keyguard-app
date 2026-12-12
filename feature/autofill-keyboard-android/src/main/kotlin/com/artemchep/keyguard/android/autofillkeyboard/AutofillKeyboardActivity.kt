package com.artemchep.keyguard.android.autofillkeyboard

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.lifecycleScope
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.LocalAppMode
import com.artemchep.keyguard.android.AutofillActivity
import com.artemchep.keyguard.android.AutofillPickTopBar
import com.artemchep.keyguard.android.AutofillScaffold
import com.artemchep.keyguard.android.BaseActivity
import com.artemchep.keyguard.android.CredentialScaffold
import com.artemchep.keyguard.android.CredentialSubtitlePassword
import com.artemchep.keyguard.android.isUserVerifiedBySession
import com.artemchep.keyguard.android.util.getParcelableCompat
import com.artemchep.keyguard.common.model.AutofillFormKind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.feature.auth.userverification.UserVerificationRoute
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardContext
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEffect
import com.artemchep.keyguard.feature.autofillkeyboard.ContextKey
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import com.artemchep.keyguard.feature.keyguard.ManualAppScreen
import com.artemchep.keyguard.feature.keyguard.ManualAppScreenOnCreate
import com.artemchep.keyguard.feature.keyguard.ManualAppScreenOnLoading
import com.artemchep.keyguard.feature.keyguard.ManualAppScreenOnUnlock
import com.artemchep.keyguard.feature.navigation.NavigationNode
import com.artemchep.keyguard.platform.recordLog
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.autofill
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.jetbrains.compose.resources.stringResource

/** The screen of the activity that the [effect] opens. */
internal fun autofillKeyboardActivityArgsOf(
    effect: AutofillKeyboardEffect.OpenScreen,
): AutofillKeyboardActivity.Args = when (effect) {
    is AutofillKeyboardEffect.OpenPicker -> AutofillKeyboardActivity.Args.of(
        mode = AutofillKeyboardActivity.Mode.Pick,
        context = effect.context,
    )

    is AutofillKeyboardEffect.OpenUnlock -> AutofillKeyboardActivity.Args.of(
        mode = AutofillKeyboardActivity.Mode.Unlock,
        context = effect.context,
    )

    is AutofillKeyboardEffect.OpenVerify -> AutofillKeyboardActivity.Args.of(
        mode = AutofillKeyboardActivity.Mode.Verify,
        context = effect.context,
        ref = effect.ref,
    )
}

/**
 * Keyguard's screens for the keyboard, which has no room for them: the
 * picker, the unlock screen, and the re-prompt verification. Each writes
 * its result to the vault's [AutofillKeyboardSelectionStore] and
 * finishes; the keyboard picks it up when the user returns to the field.
 * Going away ends the round trip of the [AutofillKeyboardCarriedContextStore],
 * so the keyboard knows the field's context when the user returns.
 */
class AutofillKeyboardActivity : BaseActivity() {
    companion object {
        private const val KEY_ARGS = "args"

        fun getIntent(
            context: Context,
            args: Args,
        ): Intent = Intent(context, AutofillKeyboardActivity::class.java).apply {
            putExtra(KEY_ARGS, args)
            setExtrasClassLoader(Args::class.java.classLoader)
            // The keyboard is a service, so the activity needs a task of
            // its own. Clear it, so a stale screen of an earlier field
            // never comes back.
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
    }

    enum class Mode {
        /** Pick an item for the context. */
        Pick,

        /** Unlock the vault. */
        Unlock,

        /** Verify the user before the re-prompt item of [Args.ref] is filled. */
        Verify,
    }

    @Parcelize
    data class Args(
        val mode: Mode,
        /** The package of the field's app, or null if unknown. */
        val packageName: String?,
        val webDomain: String?,
        val webScheme: String?,
        val formKind: AutofillFormKind = AutofillFormKind.Unknown,
        /** The item to verify the user for, in the [Mode.Verify] mode. */
        val accountId: String? = null,
        val cipherId: String? = null,
    ) : Parcelable {
        companion object {
            fun of(
                mode: Mode,
                context: AutofillKeyboardContext?,
                ref: ItemRef? = null,
            ) = Args(
                mode = mode,
                packageName = context?.packageName,
                webDomain = context?.webDomain,
                webScheme = context?.webScheme,
                formKind = context?.formKind ?: AutofillFormKind.Unknown,
                accountId = ref?.accountId,
                cipherId = ref?.cipherId,
            )
        }

        /** The key of the context to keep the result under, see [AutofillKeyboardContext.key]. */
        val key: ContextKey?
            get() = packageName?.let {
                ContextKey(
                    packageName = it,
                    webDomain = webDomain,
                    isNativeBrowserForm = formKind == AutofillFormKind.Native,
                )
            }

        val ref: ItemRef?
            get() = if (accountId != null && cipherId != null) {
                ItemRef(
                    accountId = accountId,
                    cipherId = cipherId,
                )
            } else {
                null
            }
    }

    private sealed interface UiState {
        data object Pick : UiState

        data object Loading : UiState

        class RequiresAuthentication(
            val onAuthenticated: () -> Unit,
        ) : UiState
    }

    // A re-prompt item may only be filled once the user verified
    // themselves, so hide overlays that could trick them into it.
    override val isConsentSurface: Boolean
        get() = args?.mode != Mode.Unlock

    private val args by lazy {
        val extras = intent.extras
        extras?.classLoader = Args::class.java.classLoader
        extras?.getParcelableCompat<Args>(KEY_ARGS)
    }

    private val getVaultSession by lazy { koin.get<GetVaultSession>() }

    private val carriedContextStore by lazy { koin.get<AutofillKeyboardCarriedContextStore>() }

    private val startedAt = Clock.System.now()

    private val uiStateSink = mutableStateOf<UiState>(UiState.Loading)

    private var pickJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recordLog("Opened autofill keyboard activity")
        val args = args
        if (args == null) {
            finish()
            return
        }
        when (args.mode) {
            Mode.Pick -> uiStateSink.value = UiState.Pick
            Mode.Unlock -> unlock()
            Mode.Verify -> verify(args)
        }
    }

    override fun onDestroy() {
        // Whether the user finished or cancelled.
        if (!isChangingConfigurations) {
            carriedContextStore.onScreenClosed()
        }
        super.onDestroy()
    }

    /** Waits for the vault to unlock, on the loading screen. */
    private fun unlock() {
        lifecycleScope.launch {
            // Not the vault state of the unlock screen: it may replay
            // the open vault of before the lock for a moment.
            awaitUnlocked()
            finish()
        }
    }

    private fun verify(args: Args) {
        val key = args.key
        val ref = args.ref
        if (key == null || ref == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            verifyUser()
                .autofillKeyboardSelectionStore()
                ?.grant(key, ref)
            finish()
        }
    }

    /** Picks the [secret] for the context, verifying the user first if it asks for that. */
    private fun pick(
        secret: DSecret,
        forceAddUri: Boolean,
    ) {
        val key = args?.key
            ?: return
        // A second tap while the first one waits for the verification.
        if (pickJob?.isActive == true) {
            return
        }
        pickJob = lifecycleScope.launch {
            val session = if (secret.reprompt) {
                verifyUser()
            } else {
                awaitUnlocked()
            }
            // Null if the vault locked meanwhile.
            val selectionStore = session.autofillKeyboardSelectionStore()
            val ref = secret.itemRef
            selectionStore?.select(key, ref, forceAddUri)
            if (secret.reprompt) {
                selectionStore?.grant(key, ref)
            }
            finish()
        }
    }

    /**
     * Returns the vault session once the user verified themselves in this
     * activity: by unlocking the vault here, or else on the verification
     * screen.
     */
    private suspend fun verifyUser(): MasterSession.Key {
        val session = awaitUnlocked()
        // Unlocking the vault from this screen
        // already verifies the user.
        if (isUserVerifiedBySession(session, startedAt)) {
            return session
        }
        val authenticated = CompletableDeferred<Unit>()
        uiStateSink.value = UiState.RequiresAuthentication {
            authenticated.complete(Unit)
        }
        authenticated.await()
        return session
    }

    private suspend fun awaitUnlocked(): MasterSession.Key = getVaultSession()
        .mapNotNull { it as? MasterSession.Key }
        .first()

    @Composable
    override fun Content() {
        val args = args
            ?: return
        when (val state = uiStateSink.value) {
            is UiState.Pick -> PickContent(args)
            else -> CredentialContent(args, state)
        }
    }

    @Composable
    private fun PickContent(args: Args) {
        val appMode = remember(args) {
            AppMode.Pick(
                // Any type: the Fields view fills cards and identities.
                type = null,
                args = AutofillActivity.Args(
                    applicationId = args.packageName,
                    formKind = args.formKind,
                    webDomain = args.webDomain,
                    webScheme = args.webScheme,
                    hints = AUTOFILL_KEYBOARD_MATCH_HINTS,
                ),
                onAutofill = { secret, extra ->
                    pick(
                        secret = secret,
                        forceAddUri = extra.forceAddUri,
                    )
                },
            )
        }
        CompositionLocalProvider(
            LocalAppMode provides appMode,
        ) {
            AutofillScaffold(
                topBar = {
                    AutofillPickTopBar()
                },
            )
        }
    }

    @Composable
    private fun CredentialContent(
        args: Args,
        state: UiState,
    ) {
        CredentialScaffold(
            onCancel = {
                finish()
            },
            titleText = stringResource(Res.string.autofill),
            subtitle = {
                CredentialSubtitlePassword(
                    username = args.webDomain
                        ?: args.packageName?.let { rememberAppLabel(it) }
                        .orEmpty(),
                )
            },
        ) {
            ManualAppScreen { vaultState ->
                when (vaultState) {
                    is VaultState.Create -> ManualAppScreenOnCreate(vaultState)
                    is VaultState.Unlock -> ManualAppScreenOnUnlock(vaultState)
                    is VaultState.Loading -> ManualAppScreenOnLoading(vaultState)
                    is VaultState.Main -> CredentialMainContent(state)
                }
            }
        }
    }

    @Composable
    private fun CredentialMainContent(state: UiState) {
        when (state) {
            is UiState.RequiresAuthentication -> {
                val updatedOnAuthenticated by rememberUpdatedState(state.onAuthenticated)
                val route = remember {
                    UserVerificationRoute(
                        onAuthenticated = {
                            updatedOnAuthenticated.invoke()
                        },
                    )
                }
                NavigationNode(
                    id = "user_verification",
                    route = route,
                )
            }

            // The vault is open: back to the keyboard, see [unlock].
            is UiState.Loading,
            is UiState.Pick,
            -> ManualAppScreenOnLoading(VaultState.Loading)
        }
    }
}
