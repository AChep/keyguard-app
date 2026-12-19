package com.artemchep.keyguard.android.autofill

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BlendMode
import android.graphics.drawable.Icon
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.service.autofill.*
import android.view.autofill.AutofillId
import android.widget.RemoteViews
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.autofill.inline.v1.InlineSuggestionUi.Content
import arrow.core.*
import com.artemchep.keyguard.android.AutofillActivity
import com.artemchep.keyguard.android.AutofillFakeAuthActivity
import com.artemchep.keyguard.android.AutofillSaveActivity
import com.artemchep.keyguard.android.AutofillVerifyActivity
import com.artemchep.keyguard.android.MainActivity
import com.artemchep.keyguard.android.PendingIntents
import com.artemchep.keyguard.android.autofill.v2.DefaultStructureParserV2
import com.artemchep.keyguard.android.autofill.v2.model.ParseOptions
import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.io.*
import com.artemchep.keyguard.common.model.*
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postDebug
import com.artemchep.keyguard.common.usecase.*
import com.artemchep.keyguard.di.KeyguardKoinOwner
import com.artemchep.keyguard.di.keyguardKoin
import com.artemchep.keyguard.di.resolve
import com.artemchep.keyguard.feature.home.vault.component.FormatCardGroupLength
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import org.jetbrains.compose.resources.StringResource

class KeyguardAutofillService : AutofillService(), KeyguardKoinOwner {
    companion object {
        private const val TAG = "AFService"

        /**
         * The keyboard can drop inline suggestions that arrive right after
         * it asked for them, and show its own toolbar instead. Gboard 15.1 on
         * Android 16 dropped about 1 in 20 such answers on the first tap
         * into a field, and none that came after half a second.
         */
        private val INLINE_SUGGESTIONS_MIN_RESPONSE_TIME = 500.milliseconds
    }

    private val job = Job()

    private val scope = object : CoroutineScope {
        override val coroutineContext: CoroutineContext
            get() = Dispatchers.Main + job
    }

    override val koin get() = this.keyguardKoin()

    private val getVaultSession: GetVaultSession by lazy {
        koin.get()
    }

    private val vaultFlow by lazy {
        getVaultSession.sharedAutofillVaultFlow(scope)
    }

    private val logRepository: LogRepository by lazy {
        koin.get()
    }

    private val getTotpCode: GetTotpCode by lazy {
        koin.get()
    }

    private val fillContextStore: AutofillFillContextStore by lazy {
        koin.get()
    }

    private val autofillUrlBlockCheck: AutofillUrlBlockCheck by lazy {
        koin.get()
    }

    private val prefInlineSuggestionsFlow by lazy {
        val model: GetAutofillInlineSuggestions by lazy { koin.get() }
        model()
    }

    private val prefManualSelectionFlow by lazy {
        val model: GetAutofillManualSelection by lazy { koin.get() }
        model()
    }

    private val prefRespectAutofillOffFlow by lazy {
        val model: GetAutofillRespectAutofillOff by lazy { koin.get() }
        model()
    }

    private val prefSaveRequestFlow by lazy {
        val model: GetAutofillSaveRequest by lazy { koin.get() }
        model()
    }

    private val autofillStructureParser = DefaultStructureParserV2()

    private class AbortAutofillException(
        message: String,
    ) : RuntimeException(message)

    @SuppressLint("NewApi")
    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        // The fill keyboard compares it with the time its editor started.
        val receivedAtElapsedMs = SystemClock.elapsedRealtime()
        val receivedAt = TimeSource.Monotonic.markNow()
        val probe = AutofillProbe(request)
        val fillRequestJob = getAutofillStructureIo(request)
            .effectMap { autofillStructure ->
                probe.structure = autofillStructure
                // A request with no items still tells the keyboard which
                // app or website is open.
                recordFillContext(request, autofillStructure, receivedAtElapsedMs)
                if (autofillStructure.items.isEmpty()) {
                    throw AbortAutofillException("Nothing to autofill.")
                }

                autofillStructure
            }
            .effectMap { autofillStructure ->
                // Check if any of the target URIs match any of the
                // blocked ones that work while the vault is locked.
                val urlBlocks = autofillUrlBlockCheck.matching(
                    autofillTarget = autofillStructure.toAutofillTarget(),
                    vault = null,
                )
                if (urlBlocks.any { it.blocksFill }) {
                    throw AbortAutofillException("Blocked autofill.")
                }

                // A rule that blocks only saving still fills.
                autofillStructure to urlBlocks.any { it.blocksSave }
            }
            .flatMap { (autofillStructure, saveBlocked) ->
                getAutofillResponseIo(
                    request = request,
                    autofillStructure = autofillStructure,
                    saveBlocked = saveBlocked,
                    probe = probe,
                )
            }
            .effectMap { response ->
                AutofillProbe.debugDelay()
                response
            }
            .dispatchOn(Dispatchers.Default)
            .effectMap { response ->
                val inline = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        request.inlineSuggestionsRequest != null &&
                        isInlineSuggestionsEnabled()
                if (inline) {
                    // Does not wait if the answer took longer already.
                    delay(INLINE_SUGGESTIONS_MIN_RESPONSE_TIME - receivedAt.elapsedNow())
                }
                response
            }
            .effectTap(Dispatchers.Main) { response ->
                if (cancellationSignal.isCanceled) {
                    logRepository.postDebug(AutofillProbe.TAG) {
                        probe.toJson(outcome = "canceled")
                    }
                    return@effectTap
                }

                callback.onSuccess(response)
                logRepository.postDebug(AutofillProbe.TAG) {
                    probe.toJson(outcome = "response")
                }
            }
            .handleError { e ->
                logRepository.postDebug(TAG) {
                    "Fill request: aborted because '$e'"
                }
                logRepository.postDebug(AutofillProbe.TAG) {
                    probe.toJson(outcome = "abort", reason = e.message ?: e::class.simpleName)
                }

                if (cancellationSignal.isCanceled) {
                    return@handleError
                }

                val msg = e.message ?: "Something went wrong"
                callback.onFailure(msg)
            }
            .launchIn(scope)
        cancellationSignal.setOnCancelListener {
            fillRequestJob.cancel()
        }
    }

    /**
     * Tells the fill keyboard which app, website and fields the request
     * is for. Keyguard's own fields are left out.
     */
    private fun recordFillContext(
        request: FillRequest,
        autofillStructure: AutofillStructure2,
        receivedAtElapsedMs: Long,
    ) {
        if (autofillStructure.applicationId == packageName) {
            return
        }
        val focusedId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                request.fillContexts.lastOrNull()?.focusedId
            } else {
                null
            }
        val context = AutofillFillContext(
            applicationId = autofillStructure.applicationId,
            webDomain = autofillStructure.webDomain,
            webScheme = autofillStructure.webScheme,
            webView = autofillStructure.webView,
            formKind = autofillStructure.formKind,
            focusedId = focusedId,
            fieldIds = autofillStructure.items.mapTo(mutableSetOf()) { it.id },
            receivedAtElapsedMs = receivedAtElapsedMs,
        )
        fillContextStore.record(context)
    }

    private fun getAutofillStructureIo(
        request: FillRequest,
    ) = ioEffect {
        val latestFillContext = request.fillContexts.lastOrNull()
        val assistStructureLatest = latestFillContext?.structure
        if (assistStructureLatest == null) {
            throw AbortAutofillException("No structures to fill.")
        }
        val focusedFieldId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                latestFillContext.focusedId
            } else {
                null
            }

        val respectAutofillOff = prefRespectAutofillOffFlow.first()
        autofillStructureParser
            .parse(
                assistStructureLatest,
                ParseOptions(
                    respectAutofillOff = respectAutofillOff,
                    focusedFieldId = focusedFieldId,
                ),
            )
            .toAutofillStructure2()
    }

    private fun getSaveStructureIo(
        request: SaveRequest,
    ) = ioEffect {
        val assistStructureLatest = request.fillContexts
            .map { it.structure }
            .lastOrNull()
        if (assistStructureLatest == null) {
            throw AbortAutofillException("No structures to save.")
        }

        val respectAutofillOff = prefRespectAutofillOffFlow.first()
        autofillStructureParser
            .parse(
                assistStructureLatest,
                ParseOptions(
                    respectAutofillOff = respectAutofillOff,
                ),
            )
            .toAutofillStructure2()
    }

    /**
     * @param saveBlocked An exposed blocked URI stops saving the login of the
     * form; with the vault open, the vault's own rules count as well.
     */
    private fun getAutofillResponseIo(
        request: FillRequest,
        autofillStructure: AutofillStructure2,
        saveBlocked: Boolean,
        probe: AutofillProbe,
    ) = vaultFlow
        .toIO()
        .effectMap(Dispatchers.Default) { state ->
            val autofillTarget = autofillStructure.toAutofillTarget()
            when (state) {
                is AutofillVault.Open -> {
                    // Get the suggested items only
                    val suggestedItems = state.suggestions(autofillTarget)
                    probe.vault = "open"
                    probe.suggestions = suggestedItems.size
                    // The rules that are not exposed, and the equivalent
                    // domains, count once the vault is open.
                    val anySaveBlocked = saveBlocked || autofillUrlBlockCheck
                        .matching(autofillTarget, state.urlBlocks)
                        .any { it.blocksSave }
                    suggestedItems.right() to anySaveBlocked
                }
                is AutofillVault.Locked -> {
                    probe.vault = "locked"
                    Unit.left() to saveBlocked
                }
            }
        }
        .effectMap { (r, saveBlocked) ->
            val shouldInlineSuggestions = isInlineSuggestionsEnabled()

            val forceHideManualSelection = kotlin.run {
                val targetApplicationId = autofillStructure.applicationId
                val keyguardApplicationId = packageName
                targetApplicationId == keyguardApplicationId
            }

            // build a response
            val responseBuilder = FillResponse.Builder()
            when (r) {
                is Either.Left -> {
                    if (forceHideManualSelection) {
                        throw AbortAutofillException("Can not autofill own app password.")
                    }
                    // Database is locked, create a generic
                    // sign in with option.
                    probe.response = "unlock"
                    responseBuilder.buildAuthentication(
                        type = AuthenticationType.UNLOCK,
                        struct = autofillStructure,
                        request = request,
                        canInlineSuggestions = shouldInlineSuggestions,
                    )
                }

                is Either.Right -> if (r.value.isEmpty()) {
                    if (forceHideManualSelection) {
                        throw AbortAutofillException("No match found.")
                    }
                    // No match found, create a generic option.
                    probe.response = "select"
                    responseBuilder.buildAuthentication(
                        type = AuthenticationType.SELECT,
                        struct = autofillStructure,
                        request = request,
                        canInlineSuggestions = shouldInlineSuggestions,
                    )
                } else {
                    val manualSelection = prefManualSelectionFlow.toIO().bind() &&
                            !forceHideManualSelection

                    val totalInlineSuggestionsMaxCount = if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        shouldInlineSuggestions
                    ) {
                        request.inlineSuggestionsRequest?.maxSuggestionCount
                            ?: 0 // no suggestions allowed
                    } else {
                        0
                    }
                    val secretInlineSuggestionsMaxCount =
                        if (manualSelection) totalInlineSuggestionsMaxCount - 1 else totalInlineSuggestionsMaxCount

                    probe.response = "datasets"
                    probe.datasets = 0
                    var inlineSuggestionIndex = 0
                    r.value.forEach { secret ->
                        var datasetHasInlinePresentation = false
                        val dataset = tryBuildDataset(
                            context = this,
                            secret = secret,
                            struct = autofillStructure,
                            provideInlinePresentation = {
                                if (inlineSuggestionIndex < secretInlineSuggestionsMaxCount) {
                                    tryBuildSecretInlinePresentation(
                                        request,
                                        inlineSuggestionIndex,
                                        secret,
                                    )?.also {
                                        datasetHasInlinePresentation = true
                                    }
                                } else {
                                    null
                                }
                            },
                        )
                        if (dataset != null) {
                            responseBuilder.addDataset(dataset)
                            probe.datasets = (probe.datasets ?: 0) + 1
                            if (datasetHasInlinePresentation) {
                                inlineSuggestionIndex += 1
                                probe.inlineBuilt += 1
                            }
                        }
                    }
                    if (manualSelection) {
                        val intent = AutofillActivity.getIntent(
                            context = this@KeyguardAutofillService,
                            args = AutofillActivity.Args(
                                applicationId = autofillStructure.applicationId,
                                webDomain = autofillStructure.webDomain,
                                webScheme = autofillStructure.webScheme,
                                autofillStructure2 = autofillStructure,
                            ),
                        )

                        val flags =
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        val code = PendingIntents.autofill.obtainId()
                        val pi = PendingIntent.getActivity(this, code, intent, flags)

                        val manualSelectionView = AutofillViews
                            .buildPopupEntryManual(this)

                        autofillStructure.items.forEach {
                            val autofillId = it.id
                            val builder = DatasetBuilder.create(
                                menuPresentation = manualSelectionView,
                                fields = mapOf(
                                    autofillId to null,
                                ),
                                provideInlinePresentation = {
                                    if (totalInlineSuggestionsMaxCount <= 0) {
                                        return@create null
                                    }

                                    tryBuildManualSelectionInlinePresentation(
                                        request,
                                        inlineSuggestionIndex,
                                        intent = intent,
                                    )?.also {
                                        probe.inlineBuilt += 1
                                    }
                                },
                            )
                            builder.setAuthentication(pi.intentSender)
                            responseBuilder.addDataset(builder.build())
                        }
                    }
                }
            }
            val shouldSaveRequest = shouldOfferSave(
                saveRequests = prefSaveRequestFlow.first(),
                ownApp = forceHideManualSelection,
                saveBlocked = saveBlocked,
                hints = autofillStructure.items.map { it.hint },
            )
            if (shouldSaveRequest) {
                class SaveItem(
                    val flag: Int,
                    val item: AutofillStructure2.Item,
                )

                val saveItems = mutableListOf<SaveItem>()
                autofillStructure.items
                    .distinctBy { it.hint }
                    .forEach { item ->
                        val flag = when (item.hint) {
                            AutofillHint.PASSWORD -> SaveInfo.SAVE_DATA_TYPE_PASSWORD
                            AutofillHint.EMAIL_ADDRESS -> SaveInfo.SAVE_DATA_TYPE_EMAIL_ADDRESS
                            AutofillHint.USERNAME -> SaveInfo.SAVE_DATA_TYPE_USERNAME
                            else -> return@forEach
                        }
                        saveItems += SaveItem(
                            flag = flag,
                            item = item,
                        )
                    }

                if (saveItems.isNotEmpty()) {
                    val saveInfoBuilder = SaveInfo.Builder(
                        saveItems.fold(0) { y, x -> y or x.flag },
                        saveItems
                            .map { it.item.id }
                            .toTypedArray(),
                    )
                    val saveInfo = saveInfoBuilder.build()
                    responseBuilder.setSaveInfo(saveInfo)
                }
            }
            responseBuilder
                .build()
        }

    private suspend fun isInlineSuggestionsEnabled() =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                prefInlineSuggestionsFlow.toIO()
                    .attempt().bind().isRight { it }

    private enum class AuthenticationType {
        UNLOCK,
        SELECT,
    }

    private suspend fun FillResponse.Builder.buildAuthentication(
        type: AuthenticationType,
        struct: AutofillStructure2,
        request: FillRequest,
        canInlineSuggestions: Boolean,
    ) {
        val remoteViews: RemoteViews = when (type) {
            AuthenticationType.UNLOCK -> AutofillViews.buildPopupKeyguardUnlock(
                this@KeyguardAutofillService,
                struct.webDomain,
                struct.applicationId,
            )

            AuthenticationType.SELECT -> AutofillViews.buildPopupKeyguardOpen(
                this@KeyguardAutofillService,
                struct.webDomain,
                struct.applicationId,
            )
        }

        val authIntent = AutofillActivity.getIntent(
            context = this@KeyguardAutofillService,
            args = AutofillActivity.Args(
                applicationId = struct.applicationId,
                webDomain = struct.webDomain,
                webScheme = struct.webScheme,
                autofillStructure2 = struct,
            ),
        )
        val authIntentRequestCode = PendingIntents.autofill.obtainId()
        val authIntentSender = PendingIntent.getActivity(
            this@KeyguardAutofillService,
            authIntentRequestCode,
            authIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ).intentSender

        struct.items.forEach { item ->
            val builder = DatasetBuilder.create(
                menuPresentation = remoteViews,
                fields = mapOf(
                    item.id to null,
                ),
                provideInlinePresentation = {
                    if (!canInlineSuggestions) {
                        return@create null
                    }

                    tryCreateAuthenticationInlinePresentation(
                        type,
                        request,
                        0,
                        intent = authIntent,
                    )
                },
            )
            builder.setAuthentication(authIntentSender)
            addDataset(builder.build())
        }
    }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R, lambda = 0)
    private suspend fun tryBuildDataset(
        context: Context,
        secret: DSecret,
        struct: AutofillStructure2,
        provideInlinePresentation: () -> InlinePresentation?,
    ): Dataset? {
        val title = secret.name
        val text = kotlin.run {
            secret.login?.username?.also { return@run it }
            secret.card?.number
                ?.takeUnless { secret.reprompt }
                ?.also { return@run it }
            secret.uris.firstOrNull()
                ?.uri
                ?.also { return@run it }
            null
        }
        val views = AutofillViews.buildPopupEntry(
            context = this,
            title = title,
            text = text,
        )
        val fields = DatasetBuilder.fieldsStructData(
            cipher = secret,
            structItems = struct.items,
            getTotpCode = getTotpCode,
        )
        val datasetFields = DatasetBuilder.fields(
            structItems = struct.items,
            structData = fields,
        )

        fun createDatasetBuilder(
            values: Map<AutofillId, DatasetBuilder.FieldData?> = datasetFields,
        ): Dataset.Builder {
            val builder = DatasetBuilder.create(
                menuPresentation = views,
                fields = values,
                provideInlinePresentation = provideInlinePresentation,
            )
            builder.setId(secret.id)
            return builder
        }

        val builder = createDatasetBuilder()
        try {
            val dataset = createDatasetBuilder()
                .build()
            val intent = AutofillFakeAuthActivity.getIntent(
                this,
                dataset = dataset,
                cipher = secret,
                forceAddUri = false,
                structure = struct,
            )
            val code = PendingIntents.autofill.obtainId()
            val pi = PendingIntent.getActivity(
                this,
                code,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            )

            builder.setAuthentication(pi.intentSender)
        } catch (_: Exception) {
            // Authentication is optional; return the fillable dataset without it.
        }

        // The re-prompt protects the values, so offer a dataset
        // without them that fills the fields after the user verifies.
        return AutofillVerifyActivity.buildDatasetOrNull(
            context = this,
            builder = builder,
            createEmptyBuilder = {
                createDatasetBuilder(datasetFields.mapValues { null })
            },
            cipherName = secret.name,
            requiresUserVerification = secret.reprompt,
        )
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("RestrictedApi")
    private fun tryBuildSecretInlinePresentation(
        request: FillRequest,
        index: Int,
        secret: DSecret,
    ) = tryCreateInlinePresentation(
        request = request,
        index = index,
        createPendingIntent = {
            val intent = MainActivity.getIntent(
                context = this,
            )

            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val code = PendingIntents.autofill.obtainId()
            PendingIntent.getActivity(this, code, intent, flags)
        },
        content = {
            setContentDescription(secret.name)
            setTitle(secret.name)
            val username = kotlin.run {
                secret.login?.username?.also { return@run it }
                secret.card?.number
                    // Take the last group of the
                    // card, otherwise it does not fit in.
                    ?.let { cardNumber ->
                        val cardNumberGroups = cardNumber
                            .windowed(
                                size = FormatCardGroupLength,
                                step = FormatCardGroupLength,
                                partialWindows = true,
                            )
                        if (cardNumberGroups.size < 4) {
                            return@let cardNumber
                        }

                        val cardNumberSuffix = cardNumberGroups.drop(3)
                            .joinToString(separator = " ")
                        "*$cardNumberSuffix"
                    }
                    ?.also { return@run it }
                secret.uris.firstOrNull()
                    ?.uri
                    ?.also { return@run it }
                null
            }
            username?.also(::setSubtitle)
        },
    )

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("RestrictedApi")
    private suspend fun tryBuildManualSelectionInlinePresentation(
        request: FillRequest,
        index: Int,
        intent: Intent,
    ) = tryCreateInlinePresentation(
        request = request,
        index = index,
        createPendingIntent = {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val code = PendingIntents.autofill.obtainId()
            PendingIntent.getActivity(this, code, intent, flags)
        },
        content = {
            val title = getString(Res.string.autofill_open_keyguard)
            setContentDescription(title)
            setTitle(title)
            setStartIcon(createAppIcon())
        },
    )

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun tryCreateAuthenticationInlinePresentation(
        type: AuthenticationType,
        request: FillRequest,
        index: Int,
        intent: Intent,
    ) = tryCreateInlinePresentation(
        request = request,
        index = index,
        createPendingIntent = {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val code = PendingIntents.autofill.obtainId()
            PendingIntent.getActivity(this, code, intent, flags)
        },
        content = {
            val text = when (type) {
                AuthenticationType.UNLOCK -> getString(Res.string.autofill_unlock_keyguard)
                AuthenticationType.SELECT -> getString(Res.string.autofill_open_keyguard)
            }
            setContentDescription(text)
            setTitle(text)
            setStartIcon(createAppIcon())
        },
    )

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.R)
    private inline fun tryCreateInlinePresentation(
        request: FillRequest,
        index: Int,
        createPendingIntent: () -> PendingIntent,
        content: Content.Builder.() -> Unit,
    ): InlinePresentation? {
        val spec = request.inlineSuggestionsRequest
            ?.inlinePresentationSpecs
            ?.getOrNull(index)
            ?: request.inlineSuggestionsRequest
                ?.inlinePresentationSpecs
                ?.getOrNull(0)
            ?: return null
        val imeStyle = spec.style
        if (UiVersions.getVersions(imeStyle).contains(UiVersions.INLINE_UI_VERSION_1)) {
            val pi = createPendingIntent()
            return InlinePresentation(
                InlineSuggestionUi
                    .newContentBuilder(pi)
                    .apply {
                        content(this)
                    }
                    .build().slice,
                spec,
                false,
            )
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createAppIcon() = Icon
        .createWithResource(this@KeyguardAutofillService, R.mipmap.ic_launcher)
        .apply {
            setTintBlendMode(BlendMode.DST)
        }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        getSaveStructureIo(request)
            .flatMap { autofillStructure ->
                if (autofillStructure.items.isEmpty()) {
                    throw AbortAutofillException("Nothing to autofill.")
                }

                getSaveResponseIo(
                    request = request,
                    autofillStructure = autofillStructure,
                )
            }
            .dispatchOn(Dispatchers.Default)
            .effectTap(Dispatchers.Main) { intent ->
                if (Build.VERSION.SDK_INT >= 28) {
                    val flags =
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
                    val code = PendingIntents.autofill.obtainId()
                    val pi = PendingIntent.getActivity(this, code, intent, flags)
                    callback.onSuccess(pi.intentSender)
                } else {
                    try {
                        startActivity(intent)
                    } catch (e: Exception) {
                        callback.onFailure(e.message)
                        return@effectTap
                    }
                    callback.onSuccess()
                }
            }
            .handleError { e ->
                logRepository.postDebug(TAG) {
                    "Save request: aborted because '$e'"
                }

                val msg = e.message ?: "Something went wrong"
                callback.onFailure(msg)
            }
            .launchIn(scope)
    }

    private fun getSaveResponseIo(
        request: SaveRequest,
        autofillStructure: AutofillStructure2,
    ) = ioEffect {
        val hints = autofillStructure
            .items
            .map { it.hint }
        if (!isLoginForm(hints)) {
            throw AbortAutofillException("Can only save login data.")
        }
        // The user might have blocked saving since the form was filled.
        val saveBlocked = autofillUrlBlockCheck.matching(
            autofillTarget = autofillStructure.toAutofillTarget(),
            vault = getVaultSession.vaultUrlBlocksOrNull(),
        ).any { it.blocksSave }
        if (saveBlocked) {
            throw AbortAutofillException("Blocked saving.")
        }

        AutofillSaveActivity.getIntent(
            context = this@KeyguardAutofillService,
            args = AutofillSaveActivity.Args(
                applicationId = autofillStructure.applicationId,
                webDomain = autofillStructure.webDomain,
                webScheme = autofillStructure.webScheme,
                autofillStructure2 = autofillStructure,
            ),
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }

    private suspend fun getString(res: StringResource) =
        org.jetbrains.compose.resources.getString(res)
}
