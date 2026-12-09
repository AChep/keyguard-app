package com.artemchep.keyguard.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.service.autofill.Dataset
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.LocalAppMode
import com.artemchep.keyguard.android.autofill.AutofillStructure2
import com.artemchep.keyguard.android.autofill.DatasetBuilder
import com.artemchep.keyguard.android.util.getParcelableCompat
import com.artemchep.keyguard.common.R
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.di.KeyguardKoinOwner
import com.artemchep.keyguard.platform.recordLog
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize

class AutofillActivity : BaseActivity(), KeyguardKoinOwner {
    companion object {
        private const val KEY_ARGUMENTS = "arguments"

        fun getIntent(
            context: Context,
            args: Args,
        ): Intent = Intent(context, AutofillActivity::class.java).apply {
            putExtra(KEY_ARGUMENTS, args)
        }
    }

    @Parcelize
    data class Args(
        val autofillStructure2: AutofillStructure2? = null,
        val applicationId: String? = null,
        val webDomain: String? = null,
        val webScheme: String? = null,
        /**
         * The hints to match the items with when there is
         * no [autofillStructure2] to take them from.
         */
        val hints: List<AutofillHint> = emptyList(),
    ) : Parcelable

    private val getTotpCode: GetTotpCode by lazy {
        koin.get()
    }

    private val getVaultSession: GetVaultSession by lazy {
        koin.get()
    }

    private val startedAt = Clock.System.now()

    private val args by lazy {
        intent.extras?.getParcelableCompat<Args>(KEY_ARGUMENTS)
            ?: Args(
                applicationId = packageName,
            )
    }

    private suspend fun tryBuildDataset(
        context: Context,
        secret: DSecret,
        forceAddUri: Boolean,
        struct: AutofillStructure2,
        requiresUserVerification: Boolean,
    ): Dataset? = withContext(Dispatchers.Default) {
        val views = RemoteViews(context.packageName, R.layout.item_autofill_entry).apply {
            setTextViewText(R.id.autofill_entry_name, secret.name)
            val username = kotlin.run {
                secret.login?.username?.also { return@run it }
                secret.card?.number
                    ?.takeUnless { secret.reprompt }
                    ?.also { return@run it }
                secret.uris.firstOrNull()
                    ?.uri
                    ?.also { return@run it }
                null
            }
            if (username != null) {
                setTextViewText(R.id.autofill_entry_username, username)
            } else {
                setViewVisibility(R.id.autofill_entry_username, View.GONE)
            }
        }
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
                // we are not rendering those anyway
                provideInlinePresentation = { null },
            )
            builder.setId(secret.id)
            return builder
        }

        val builder = createDatasetBuilder()
        try {
            val dataset = createDatasetBuilder().build()
            val intent = AutofillFakeAuthActivity.getIntent(
                this@AutofillActivity,
                dataset = dataset,
                cipher = secret,
                forceAddUri = forceAddUri,
                structure = struct,
            )
            val code = PendingIntents.autofill.obtainId()
            val pi = PendingIntent.getActivity(
                this@AutofillActivity,
                code,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            )

            builder.setAuthentication(pi.intentSender)
        } catch (_: Exception) {
            // Authentication is optional; return the fillable dataset without it.
        }

        // The re-prompt protects the values, so return a dataset
        // without them that fills the fields after the user verifies.
        AutofillVerifyActivity.buildDatasetOrNull(
            context = this@AutofillActivity,
            builder = builder,
            createEmptyBuilder = {
                createDatasetBuilder(datasetFields.mapValues { null })
            },
            cipherName = secret.name,
            requiresUserVerification = requiresUserVerification,
        )
    }

    private fun autofill(
        secret: DSecret,
        forceAddUri: Boolean,
    ) {
        val struct = args.autofillStructure2
            ?: return
        lifecycleScope.launch {
            // Unlocking the vault from this screen
            // already verifies the user.
            val userVerified = kotlin.run {
                val session = getVaultSession().first() as? MasterSession.Key
                    ?: return@run false
                isUserVerifiedBySession(session, startedAt)
            }
            val dataset = tryBuildDataset(
                context = this@AutofillActivity,
                secret = secret,
                forceAddUri = forceAddUri,
                struct = struct,
                requiresUserVerification = secret.reprompt && !userVerified,
            )
            if (dataset != null) {
                val intent = Intent().apply {
                    putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset)
                }
                setResult(RESULT_OK, intent)
                finish()
            } else {
                // TODO: Show a message or something
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recordLog("Opened autofill pick activity")
    }

    @Composable
    override fun Content() {
        CompositionLocalProvider(
            LocalAppMode provides AppMode.Pick(
                type = kotlin.run {
                    val loginSearch = args.autofillStructure2?.items?.any {
                        it.hint == AutofillHint.PASSWORD ||
                                it.hint == AutofillHint.PHONE_NUMBER ||
                                it.hint == AutofillHint.EMAIL_ADDRESS ||
                                it.hint == AutofillHint.USERNAME ||
                                it.hint == AutofillHint.APP_OTP
                    } == true
                    val cardSearch = args.autofillStructure2?.items?.any {
                        it.hint == AutofillHint.CREDIT_CARD_NUMBER ||
                                it.hint == AutofillHint.CREDIT_CARD_SECURITY_CODE ||
                                it.hint == AutofillHint.CREDIT_CARD_EXPIRATION_DATE ||
                                it.hint == AutofillHint.CREDIT_CARD_EXPIRATION_DAY ||
                                it.hint == AutofillHint.CREDIT_CARD_EXPIRATION_YEAR ||
                                it.hint == AutofillHint.CREDIT_CARD_EXPIRATION_MONTH
                    } == true
                    if (loginSearch && cardSearch) {
                        null
                    } else if (loginSearch) {
                        DSecret.Type.Login
                    } else if (cardSearch) {
                        DSecret.Type.Card
                    } else {
                        null
                    }
                },
                args = args,
                onAutofill = { cipher, extra ->
                    autofill(
                        secret = cipher,
                        forceAddUri = extra.forceAddUri,
                    )
                },
            ),
        ) {
            AutofillScaffold(
                topBar = {
                    AutofillPickTopBar()
                },
            )
        }
    }
}
