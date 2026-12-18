package com.artemchep.keyguard.feature.generator

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBox
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Domain
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import arrow.core.Either
import arrow.core.compose
import arrow.core.getOrElse
import arrow.core.partially1
import arrow.core.right
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.handleErrorTap
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.io.shared
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.model.DGeneratorEmailRelay
import com.artemchep.keyguard.common.model.DGeneratorHistory
import com.artemchep.keyguard.common.model.DGeneratorWordlist
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.GpgKeyConfig
import com.artemchep.keyguard.common.model.GpgKeyVersion
import com.artemchep.keyguard.common.service.crypto.gpgKeyIdFromFingerprintOrNull
import com.artemchep.keyguard.common.model.GpgKeyExpiry
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.KeyPairConfig
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.GeneratorInputError
import com.artemchep.keyguard.common.model.GPG_KEY_NAME_RESERVED_CHARS
import com.artemchep.keyguard.common.model.PasswordGeneratorConfigBuilder2
import com.artemchep.keyguard.common.model.build
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.model.isExpensive
import com.artemchep.keyguard.common.model.isValid
import com.artemchep.keyguard.common.model.validateDomain
import com.artemchep.keyguard.common.model.validateEmail
import com.artemchep.keyguard.common.model.validateName
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.relays.EmailRelayRegistry
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.AddGeneratorHistory
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetEmailRelays
import com.artemchep.keyguard.common.usecase.GetPassword
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetWordlistPrimitive
import com.artemchep.keyguard.common.usecase.GetWordlists
import com.artemchep.keyguard.common.usecase.GpgKeyExport
import com.artemchep.keyguard.common.usecase.GpgKeyPrivateExport
import com.artemchep.keyguard.common.usecase.GpgKeyPublicExport
import com.artemchep.keyguard.common.usecase.KeyPairExport
import com.artemchep.keyguard.common.usecase.KeyPrivateExport
import com.artemchep.keyguard.common.usecase.KeyPublicExport
import com.artemchep.keyguard.common.usecase.NumberFormatter
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.feature.auth.common.IntFieldModel
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.toModel
import com.artemchep.keyguard.feature.auth.common.util.ValidationUri
import com.artemchep.keyguard.feature.auth.common.util.validateUri
import com.artemchep.keyguard.feature.crashlytics.crashlyticsTap
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerRoute
import com.artemchep.keyguard.feature.datedaypicker.createDateDayPickerDialogIntent
import com.artemchep.keyguard.feature.generator.emailrelay.EmailRelayListRoute
import com.artemchep.keyguard.feature.generator.gpgkey.GpgKeyActions
import com.artemchep.keyguard.feature.generator.history.GeneratorHistoryRoute
import com.artemchep.keyguard.feature.generator.sshkey.SshKeyActions
import com.artemchep.keyguard.feature.generator.util.findBestUserEmailOrNull
import com.artemchep.keyguard.feature.generator.wordlist.WordlistsRoute
import com.artemchep.keyguard.feature.gpgkey.GpgKeyExpiryPreset
import com.artemchep.keyguard.feature.gpgkey.defaultGpgKeyExpirationDate
import com.artemchep.keyguard.feature.gpgkey.gpgKeyExpirationDateRange
import com.artemchep.keyguard.feature.gpgkey.normalizeGpgKeyCustomExpiryDate
import com.artemchep.keyguard.feature.gpgkey.shortDescription
import com.artemchep.keyguard.feature.gpgkey.titleResource
import com.artemchep.keyguard.feature.gpgkey.userids.buildGpgUserId
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.LeAddRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.generatorTarget
import com.artemchep.keyguard.isPublicEmailDomain
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatItemLayout
import com.artemchep.keyguard.ui.PLACEHOLDER_EMAIL
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardGpgKey
import com.artemchep.keyguard.ui.icons.KeyguardIcons
import com.artemchep.keyguard.ui.icons.KeyguardWordlist
import com.artemchep.keyguard.ui.icons.custom.FormatLetterCaseLower
import com.artemchep.keyguard.ui.icons.custom.FormatLetterCaseUpper
import com.artemchep.keyguard.ui.icons.custom.Numeric
import com.artemchep.keyguard.ui.icons.custom.Symbol
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.iconSmall
import com.artemchep.keyguard.ui.theme.isDark
import io.ktor.http.URLBuilder
import kotlin.time.Clock
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.currentKoinScope
import com.artemchep.keyguard.ui.theme.toColor

private const val TIP_VISIBLE = true

private const val PASSWORD_LENGTH_DEFAULT = GeneratorPersistedKeys.Password.LENGTH_DEFAULT
private const val PASSWORD_LENGTH_MIN = GeneratorPersistedKeys.Password.LENGTH_MIN
private const val PASSWORD_LENGTH_MAX = GeneratorPersistedKeys.Password.LENGTH_MAX
private const val PASSWORD_INCLUDE_UPPERCASE_CHARS_DEFAULT =
    GeneratorPersistedKeys.Password.INCLUDE_UPPERCASE_CHARS_DEFAULT
private const val PASSWORD_INCLUDE_UPPERCASE_CHARS_MIN_DEFAULT =
    GeneratorPersistedKeys.Password.INCLUDE_UPPERCASE_CHARS_MIN_DEFAULT
private const val PASSWORD_INCLUDE_LOWERCASE_CHARS_DEFAULT =
    GeneratorPersistedKeys.Password.INCLUDE_LOWERCASE_CHARS_DEFAULT
private const val PASSWORD_INCLUDE_LOWERCASE_CHARS_MIN_DEFAULT =
    GeneratorPersistedKeys.Password.INCLUDE_LOWERCASE_CHARS_MIN_DEFAULT
private const val PASSWORD_INCLUDE_NUMBERS_DEFAULT = GeneratorPersistedKeys.Password.INCLUDE_NUMBERS_DEFAULT
private const val PASSWORD_INCLUDE_NUMBERS_MIN_DEFAULT = GeneratorPersistedKeys.Password.INCLUDE_NUMBERS_MIN_DEFAULT
private const val PASSWORD_INCLUDE_SYMBOLS_DEFAULT = GeneratorPersistedKeys.Password.INCLUDE_SYMBOLS_DEFAULT
private const val PASSWORD_INCLUDE_SYMBOLS_MIN_DEFAULT = GeneratorPersistedKeys.Password.INCLUDE_SYMBOLS_MIN_DEFAULT
private const val PASSWORD_EXCLUDE_SIMILAR_CHARS = GeneratorPersistedKeys.Password.EXCLUDE_SIMILAR_CHARS_DEFAULT
private const val PASSWORD_EXCLUDE_AMBIGUOUS_CHARS = GeneratorPersistedKeys.Password.EXCLUDE_AMBIGUOUS_CHARS_DEFAULT

private const val PASSPHRASE_LENGTH_DEFAULT = 5L
private const val PASSPHRASE_LENGTH_MIN = 1
private const val PASSPHRASE_LENGTH_MAX = 20
private const val PASSPHRASE_DELIMITER_DEFAULT = "-"
private const val PASSPHRASE_CAPITALIZE_DEFAULT = false
private const val PASSPHRASE_NUMBER_DEFAULT = false
private const val PASSPHRASE_WORDLIST_ID_DEFAULT = -1L

private const val USERNAME_LENGTH_DEFAULT = 2L
private const val USERNAME_LENGTH_MIN = 1
private const val USERNAME_LENGTH_MAX = 10
private const val USERNAME_DELIMITER_DEFAULT = ""
private const val USERNAME_CAPITALIZE_DEFAULT = true
private const val USERNAME_NUMBER_DEFAULT = true
private const val USERNAME_CUSTOM_WORD_DEFAULT = ""
private const val USERNAME_WORDLIST_ID_DEFAULT = -1L

private const val EMAIL_CATCH_ALL_LENGTH_DEFAULT = 5L
private const val EMAIL_CATCH_ALL_LENGTH_MIN = 3
private const val EMAIL_CATCH_ALL_LENGTH_MAX = 10

private const val EMAIL_PLUS_ADDRESSING_LENGTH_DEFAULT = 5L
private const val EMAIL_PLUS_ADDRESSING_LENGTH_MIN = 3
private const val EMAIL_PLUS_ADDRESSING_LENGTH_MAX = 10

private const val EMAIL_SUBDOMAIN_ADDRESSING_LENGTH_DEFAULT = 5L
private const val EMAIL_SUBDOMAIN_ADDRESSING_LENGTH_MIN = 3
private const val EMAIL_SUBDOMAIN_ADDRESSING_LENGTH_MAX = 10

private const val KEY_PAIR_RSA_LENGTH_DEFAULT = "4096"

// The generator offers ECDSA once and picks its curve separately, as it
// picks the length of an RSA key. Each curve is still a key type of its own.
private const val KEY_PAIR_TYPE_ECDSA = "ecdsa"
private val KEY_PAIR_ECDSA_CURVE_DEFAULT = KeyPairGenerator.EcdsaCurve.default.key

private class KeyPairTypeOption(
    val key: String,
    val title: String,
    val text: TextHolder,
)

// ECDSA is the default key type, so it comes first.
private val keyPairTypeOptions = listOf(
    KeyPairTypeOption(
        key = KEY_PAIR_TYPE_ECDSA,
        title = "ECDSA",
        text = TextHolder.Res(Res.string.generator_key_ecdsa_text),
    ),
) + KeyPair.Type.entries
    .filter { type -> KeyPairGenerator.EcdsaCurve.of(type) == null }
    .map { type ->
        KeyPairTypeOption(
            key = type.key,
            title = type.title,
            text = type.shortDescription,
        )
    }
private val GPG_KEY_RSA_LENGTH_DEFAULT = GpgKeyConfig.RsaLength.default.size.toString()
private val GPG_KEY_EXPIRY_DEFAULT = GpgKeyExpiryPreset.default.key

private const val PIN_CODE_LENGTH_DEFAULT = 4L
private const val PIN_CODE_LENGTH_MIN = 3

// Most not be longer than 9, because of the details of
// the internal implementation.
private const val PIN_CODE_LENGTH_MAX = 9

@Composable
fun produceGeneratorState(
    mode: AppMode,
    args: GeneratorRoute.Args,
    key: String? = null,
) = with(currentKoinScope()) {
    produceGeneratorState(
        mode = mode,
        args = args,
        key = key,
        addGeneratorHistory = getOrNull(),
        getPassword = get(),
        getPasswordStrength = get(),
        getProfiles = getOrNull(),
        getEmailRelays = getOrNull(),
        getWordlists = getOrNull(),
        getWordlistPrimitive = getOrNull(),
        cryptoGenerator = get(),
        keyPairExport = get(),
        publicKeyExport = get(),
        privateKeyExport = get(),
        gpgKeyExport = get(),
        gpgPublicKeyExport = get(),
        gpgPrivateKeyExport = get(),
        numberFormatter = get(),
        dateFormatter = get(),
        getCanWrite = get(),
        tldService = get(),
        clipboardService = get(),
        emailRelays = get<EmailRelayRegistry>().values,
    )
}

const val GENERATOR_KEY_ARG_URIS = "args:context"

private const val PREFIX_PASSWORD = GeneratorPersistedKeys.Password.PREFIX
private const val PREFIX_PASSPHRASE = "passphrase"
private const val PREFIX_USERNAME = "username"
private const val PREFIX_EMAIL_CATCH_ALL = "email_catch_all"
private const val PREFIX_EMAIL_PLUS_ADDRESSING = "email_plus_addressing"
private const val PREFIX_EMAIL_SUBDOMAIN_ADDRESSING = "email_subdomain_addressing"
private const val PREFIX_KEY_PAIR = "key_pair"
private const val PREFIX_GPG_KEY = "gpg_key"
private const val PREFIX_PIN_CODE = "pin_code"

private data class WordlistResult(
    val id: Long,
    val words: List<String>,
)

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalMaterial3Api::class)
@Composable
fun produceGeneratorState(
    mode: AppMode,
    args: GeneratorRoute.Args,
    key: String? = null,
    addGeneratorHistory: AddGeneratorHistory?,
    getPassword: GetPassword,
    getPasswordStrength: GetPasswordStrength,
    getProfiles: GetProfiles?,
    getEmailRelays: GetEmailRelays?,
    getWordlists: GetWordlists?,
    getWordlistPrimitive: GetWordlistPrimitive?,
    cryptoGenerator: CryptoGenerator,
    keyPairExport: KeyPairExport,
    publicKeyExport: KeyPublicExport,
    privateKeyExport: KeyPrivateExport,
    gpgKeyExport: GpgKeyExport,
    gpgPublicKeyExport: GpgKeyPublicExport,
    gpgPrivateKeyExport: GpgKeyPrivateExport,
    numberFormatter: NumberFormatter,
    dateFormatter: DateFormatter,
    getCanWrite: GetCanWrite,
    tldService: TldService,
    clipboardService: ClipboardService,
    emailRelays: List<EmailRelay>,
): Loadable<GeneratorState> = produceScreenState(
    initial = Loadable.Loading,
    key = key?.let { "$it:" }.orEmpty() + "autofill",
    args = arrayOf(
        args,
        getPassword,
        getPasswordStrength,
        getCanWrite,
        clipboardService,
        dateFormatter,
    ),
) {
    generatorStateProducer(
        mode = mode,
        args = args,
        key = key,
        addGeneratorHistory = addGeneratorHistory,
        getPassword = getPassword,
        getPasswordStrength = getPasswordStrength,
        getProfiles = getProfiles,
        getEmailRelays = getEmailRelays,
        getWordlists = getWordlists,
        getWordlistPrimitive = getWordlistPrimitive,
        cryptoGenerator = cryptoGenerator,
        keyPairExport = keyPairExport,
        publicKeyExport = publicKeyExport,
        privateKeyExport = privateKeyExport,
        gpgKeyExport = gpgKeyExport,
        gpgPublicKeyExport = gpgPublicKeyExport,
        gpgPrivateKeyExport = gpgPrivateKeyExport,
        numberFormatter = numberFormatter,
        dateFormatter = dateFormatter,
        getCanWrite = getCanWrite,
        tldService = tldService,
        clipboardService = clipboardService,
        emailRelays = emailRelays,
    )
}

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalMaterial3Api::class)
suspend fun RememberStateFlowScope.generatorStateProducer(
    mode: AppMode,
    args: GeneratorRoute.Args,
    key: String? = null,
    addGeneratorHistory: AddGeneratorHistory?,
    getPassword: GetPassword,
    getPasswordStrength: GetPasswordStrength,
    getProfiles: GetProfiles?,
    getEmailRelays: GetEmailRelays?,
    getWordlists: GetWordlists?,
    getWordlistPrimitive: GetWordlistPrimitive?,
    cryptoGenerator: CryptoGenerator,
    keyPairExport: KeyPairExport,
    publicKeyExport: KeyPublicExport,
    privateKeyExport: KeyPrivateExport,
    gpgKeyExport: GpgKeyExport,
    gpgPublicKeyExport: GpgKeyPublicExport,
    gpgPrivateKeyExport: GpgKeyPrivateExport,
    numberFormatter: NumberFormatter,
    dateFormatter: DateFormatter,
    getCanWrite: GetCanWrite,
    tldService: TldService,
    clipboardService: ClipboardService,
    emailRelays: List<EmailRelay>,
): Flow<Loadable<GeneratorState>> {
    val generatorContext = mode.generatorTarget
    val copyItemFactory = copier()

    val webUriContextWordsRaw = mutablePersistedFlow(GENERATOR_KEY_ARG_URIS) {
        args.context.uris
    }
    val webUriContextWordsFlow = webUriContextWordsRaw
        .map { uris ->
            getWebUriContextWords(
                tldService = tldService,
                uris = uris.toList(),
            )
        }

    fun checkTypeMatchesArgs(type: GeneratorType2) =
        (type.password && args.password) ||
                (type.sshKey && args.sshKey) ||
                (type.gpgKey && args.gpgKey) ||
                (type.username && args.username)

    val typesAllStatic = listOf(
        GeneratorType2.Password,
        GeneratorType2.Passphrase,
        GeneratorType2.PinCode,
        GeneratorType2.Username,
        GeneratorType2.EmailCatchAll,
        GeneratorType2.EmailPlusAddressing,
        GeneratorType2.EmailSubdomainAddressing,
        GeneratorType2.SshKey,
        GeneratorType2.GpgKey,
    ).filter(::checkTypeMatchesArgs)
    val typesRelayFlow = if (getEmailRelays != null && args.username) {
        getEmailRelays()
            .map { relays ->
                relays
                    .mapNotNull { config ->
                        val emailRelay = emailRelays
                            .firstOrNull { it.type == config.type }
                            ?: return@mapNotNull null
                        GeneratorType2.EmailRelay(
                            emailRelay = emailRelay,
                            config = config,
                        )
                    }
            }
    } else {
        flowOf(emptyList())
    }
    val typesAllFlow = typesRelayFlow
        .map { typesRelay ->
            // Combine and filter all the possible
            // generator types.
            sequence<GeneratorType2> {
                var emittedRelays = false
                typesAllStatic.forEach { type ->
                    // inject the relays above usernames
                    if (type.group == GENERATOR_TYPE_GROUP_USERNAME) kotlin.run {
                        if (emittedRelays) {
                            return@run
                        }

                        emittedRelays = true
                        typesRelay.forEach { type ->
                            yield(type)
                        }
                    }

                    yield(type)
                }
            }
                .run {
                    // Double check that we do not emit
                    // unsupported types.
                    if (!isRelease) {
                        onEach { type ->
                            require(checkTypeMatchesArgs(type)) {
                                "Generator type '${type.key}' doesn't match any of the " +
                                        "types user wants: $args"
                            }
                        }
                    } else {
                        this
                    }
                }
                .toPersistentList()
        }

    val getUserEmailDefaultIo = if (getProfiles != null) {
        getProfiles()
            .toIO()
    } else {
        val e = RuntimeException("Profiles are not available in this environment.")
        ioRaise(e)
    }
        .map { profiles ->
            profiles
                .findBestUserEmailOrNull()
        }
        .shared("getUserEmailDefaultIo")

    val getUserDomainDefaultIo = getUserEmailDefaultIo
        .map { email ->
            email
                ?.substringAfterLast('@', missingDelimiterValue = "")
                ?.takeUnless { domain ->
                    // Catch-all email can not be setup for a
                    // public email server.
                    isPublicEmailDomain(domain)
                }
        }
        .shared("getUserDomainDefaultIo")

    val storage = kotlin.run {
        val disk = loadDiskHandle(
            key = GeneratorPersistedKeys.storage(
                key = key,
                storageKey = args.storageKey,
            ),
            global = true,
        )
        PersistedStorage.InDisk(disk)
    }
    // common
    val typeDefaultName = typesAllStatic
        .firstOrNull()
        ?.key
        ?: GeneratorType2.Password.key
    val typeSink = mutablePersistedFlow(
        key = "type",
        storage = storage,
    ) { typeDefaultName }
    // Auto-fix the current type if it
    // gets out of the variants.
    typesAllFlow
        .onEach { items ->
            val shouldAutoSelect = items.none { it.key == typeSink.value }
            if (shouldAutoSelect) {
                typeSink.value = items.firstOrNull()?.key
                    ?: typeDefaultName
            }
        }
        .launchIn(screenScope)
    val typeFlow = typeSink
        .combine(typesAllFlow) { typeKey, items ->
            items.firstOrNull { it.key == typeKey }
                ?: items.firstOrNull()
                ?: GeneratorType2.Password
        }
    val tipVisibleSink = mutablePersistedFlow(
        key = "tip.visible",
        storage = storage,
    ) { TIP_VISIBLE }

    fun hideTip() {
        tipVisibleSink.value = false
    }

    // Wordlists
    val customWordlistsFlow = kotlin
        .run {
            val customWordlistsFlow = getWordlists
                ?.let { useCase ->
                    useCase()
                        .attempt()
                        .map {
                            // If some thing goes wrong, then
                            // just ignore invalid values.
                            it.getOrElse { emptyList() }
                        }
                }
                ?: flowOf(emptyList())
            customWordlistsFlow
        }
        .shareInScreenScope()

    suspend fun wordlistFilterItem(
        wordlistId: Long?,
        wordlists: List<DGeneratorWordlist>,
        onSelect: (Long) -> Unit,
    ): GeneratorState.Filter.Item.Enum.Model {
        val defaultWordlistName = "EFF long wordlist"

        val wordlist = wordlists
            .firstOrNull { it.idRaw == wordlistId }
        val dropdown = buildContextItems {
            section {
                val quantity = 7776
                val text = translate(
                    Res.plurals.word_count_plural,
                    quantity,
                    numberFormatter.formatNumber(quantity),
                )
                val selected = wordlistId == null || wordlistId <= 0L
                this += FlatItemAction(
                    id = "generator.wordlist.default",
                    title = TextHolder.Value(defaultWordlistName),
                    text = TextHolder.Value(text),
                    selected = selected,
                    onClick = onSelect
                        .partially1(0),
                )
            }
            section {
                wordlists.forEach { wordlist ->
                    val selected = wordlistId == wordlist.idRaw
                    val quantity = wordlist.wordCount.toInt()
                    val text = translate(
                        Res.plurals.word_count_plural,
                        quantity,
                        numberFormatter.formatNumber(quantity),
                    )
                    this += FlatItemAction(
                        id = "generator.wordlist.${wordlist.idRaw}",
                        title = TextHolder.Value(wordlist.name),
                        leading = {
                            val backgroundColor = if (MaterialTheme.colorScheme.isDark) {
                                wordlist.accentColor.dark
                            } else {
                                wordlist.accentColor.light
                            }.toColor()
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .background(backgroundColor, shape = CircleShape),
                            )
                        },
                        text = TextHolder.Value(text),
                        selected = selected,
                        onClick = onSelect
                            .partially1(wordlist.idRaw)
                            .takeIf { quantity > 0 },
                    )
                }
            }
        }
        return GeneratorState.Filter.Item.Enum.Model(
            value = wordlist?.name
                ?: defaultWordlistName,
            dropdown = dropdown,
        )
    }

    fun wordlist(
        wordlistIdFlow: Flow<Long>,
    ): Flow<WordlistResult?> = wordlistIdFlow
        .flatMapLatest { id ->
            getWordlistPrimitive
                ?.let { useCase ->
                    useCase(id)
                        .attempt()
                        .map { wordsResult ->
                            val words = wordsResult.getOrNull()
                                ?: return@map null
                            WordlistResult(
                                id = id,
                                words = words,
                            )
                        }
                }
            // use default wordlist
                ?: flowOf(null)
        }

    // password
    val passwordLengthSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.LENGTH,
        storage = storage,
    ) { PASSWORD_LENGTH_DEFAULT }
    val passwordIncludeUppercaseCharactersSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_UPPERCASE_CHARS,
        storage = storage,
    ) { PASSWORD_INCLUDE_UPPERCASE_CHARS_DEFAULT }
    val passwordIncludeUppercaseCharactersMinSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_UPPERCASE_CHARS_MIN,
        storage = storage,
    ) { PASSWORD_INCLUDE_UPPERCASE_CHARS_MIN_DEFAULT }
    val passwordIncludeLowercaseCharactersSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_LOWERCASE_CHARS,
        storage = storage,
    ) { PASSWORD_INCLUDE_LOWERCASE_CHARS_DEFAULT }
    val passwordIncludeLowercaseCharactersMinSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_LOWERCASE_CHARS_MIN,
        storage = storage,
    ) { PASSWORD_INCLUDE_LOWERCASE_CHARS_MIN_DEFAULT }
    val passwordIncludeNumbersSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_NUMBERS,
        storage = storage,
    ) { PASSWORD_INCLUDE_NUMBERS_DEFAULT }
    val passwordIncludeNumbersMinSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_NUMBERS_MIN,
        storage = storage,
    ) { PASSWORD_INCLUDE_NUMBERS_MIN_DEFAULT }
    val passwordIncludeSymbolsSink = mutablePersistedFlow(
        GeneratorPersistedKeys.Password.INCLUDE_SYMBOLS,
        storage = storage,
    ) { PASSWORD_INCLUDE_SYMBOLS_DEFAULT }
    val passwordIncludeSymbolsMinSink = mutablePersistedFlow(
        key = GeneratorPersistedKeys.Password.INCLUDE_SYMBOLS_MIN,
        storage = storage,
    ) { PASSWORD_INCLUDE_SYMBOLS_MIN_DEFAULT }
    val passwordExcludeSimilarCharactersSink = mutablePersistedFlow(
        GeneratorPersistedKeys.Password.EXCLUDE_SIMILAR_CHARS,
        storage = storage,
    ) { PASSWORD_EXCLUDE_SIMILAR_CHARS }
    val passwordExcludeAmbiguousCharactersSink = mutablePersistedFlow(
        GeneratorPersistedKeys.Password.EXCLUDE_AMBIGUOUS_CHARS,
        storage = storage,
    ) { PASSWORD_EXCLUDE_AMBIGUOUS_CHARS }
    // passphrase
    val passphraseLengthSink = mutablePersistedFlow(
        key = "$PREFIX_PASSPHRASE.length",
        storage = storage,
    ) { PASSPHRASE_LENGTH_DEFAULT }
    val passphraseDelimiterHandle = textFieldHandle(
        key = "$PREFIX_PASSPHRASE.delimiter",
        initial = PASSPHRASE_DELIMITER_DEFAULT,
        storage = storage,
    )
    val passphraseCapitalizeSink = mutablePersistedFlow(
        key = "$PREFIX_PASSPHRASE.capitalize",
        storage = storage,
    ) { PASSPHRASE_CAPITALIZE_DEFAULT }
    val passphraseIncludeNumberSink = mutablePersistedFlow(
        key = "$PREFIX_PASSPHRASE.include_number",
        storage = storage,
    ) { PASSPHRASE_NUMBER_DEFAULT }
    val passphraseWordlistIdSink = mutablePersistedFlow(
        key = "$PREFIX_PASSPHRASE.wordlist_id",
        storage = storage,
    ) { PASSPHRASE_WORDLIST_ID_DEFAULT }
    val passphraseWordlistFlow = wordlist(passphraseWordlistIdSink)
    // pin-code
    val pinCodeLengthSink = mutablePersistedFlow(
        key = "$PREFIX_PIN_CODE.length",
        storage = storage,
    ) { PIN_CODE_LENGTH_DEFAULT }
    // username
    val usernameLengthSink = mutablePersistedFlow(
        key = "$PREFIX_USERNAME.length",
        storage = storage,
    ) { USERNAME_LENGTH_DEFAULT }
    val usernameDelimiterHandle = textFieldHandle(
        key = "$PREFIX_USERNAME.delimiter",
        initial = USERNAME_DELIMITER_DEFAULT,
        storage = storage,
    )
    val usernameCapitalizeSink = mutablePersistedFlow(
        key = "$PREFIX_USERNAME.capitalize",
        storage = storage,
    ) { USERNAME_CAPITALIZE_DEFAULT }
    val usernameIncludeNumberSink = mutablePersistedFlow(
        key = "$PREFIX_USERNAME.include_number",
        storage = storage,
    ) { USERNAME_NUMBER_DEFAULT }
    val usernameCustomWordHandle = textFieldHandle(
        key = "$PREFIX_USERNAME.custom_word",
        initial = USERNAME_CUSTOM_WORD_DEFAULT,
        storage = storage,
    )
    val usernameWordlistIdSink = mutablePersistedFlow(
        key = "$PREFIX_USERNAME.wordlist_id",
        storage = storage,
    ) { USERNAME_WORDLIST_ID_DEFAULT }
    val usernameWordlistFlow = wordlist(usernameWordlistIdSink)
    // email catch all
    val emailCatchAllLengthSink = mutablePersistedFlow(
        key = "$PREFIX_EMAIL_CATCH_ALL.length",
        storage = storage,
    ) { EMAIL_CATCH_ALL_LENGTH_DEFAULT }
    val emailCatchAllDomainHandle = textFieldHandle(
        key = "$PREFIX_EMAIL_CATCH_ALL.domain",
        storage = storage,
    )
    if (emailCatchAllDomainHandle.sink.value.text.isEmpty()) {
        emailCatchAllDomainHandle.setText(
            getUserDomainDefaultIo.attempt().bind().getOrNull().orEmpty(),
        )
    }
    // email plus addressing
    val emailPlusAddressingLengthSink = mutablePersistedFlow(
        key = "$PREFIX_EMAIL_PLUS_ADDRESSING.length",
        storage = storage,
    ) { EMAIL_PLUS_ADDRESSING_LENGTH_DEFAULT }
    val emailPlusAddressingEmailHandle = textFieldHandle(
        key = "$PREFIX_EMAIL_PLUS_ADDRESSING.email",
        storage = storage,
    )
    if (emailPlusAddressingEmailHandle.sink.value.text.isEmpty()) {
        emailPlusAddressingEmailHandle.setText(
            getUserEmailDefaultIo.attempt().bind().getOrNull().orEmpty(),
        )
    }
    // email subdomain addressing
    val emailSubdomainAddressingLengthSink = mutablePersistedFlow(
        key = "$PREFIX_EMAIL_SUBDOMAIN_ADDRESSING.length",
        storage = storage,
    ) { EMAIL_SUBDOMAIN_ADDRESSING_LENGTH_DEFAULT }
    val emailSubdomainAddressingEmailHandle = textFieldHandle(
        key = "$PREFIX_EMAIL_SUBDOMAIN_ADDRESSING.email",
        storage = storage,
    )
    if (emailSubdomainAddressingEmailHandle.sink.value.text.isEmpty()) {
        emailSubdomainAddressingEmailHandle.setText(
            getUserEmailDefaultIo.attempt().bind().getOrNull().orEmpty()
                .takeIf { email ->
                    !isPublicEmailDomain(email.substringAfterLast('@', ""))
                }
                .orEmpty(),
        )
    }
    // key pair
    val keyPairTypeSink = mutablePersistedFlow(
        key = "$PREFIX_KEY_PAIR.type",
        storage = storage,
    ) { KeyPair.Type.default.key }
    val keyPairRsaLengthSink = mutablePersistedFlow(
        key = "$PREFIX_KEY_PAIR.rsa.length",
        storage = storage,
    ) { KEY_PAIR_RSA_LENGTH_DEFAULT }
    val keyPairEcdsaCurveSink = mutablePersistedFlow(
        key = "$PREFIX_KEY_PAIR.ecdsa.curve",
        storage = storage,
    ) { KEY_PAIR_ECDSA_CURVE_DEFAULT }
    // gpg key
    val gpgKeyTypeSink = mutablePersistedFlow(
        key = "$PREFIX_GPG_KEY.type",
        storage = storage,
    ) { GpgKeyConfig.Type.default.key }
    val gpgKeyVersionSink = mutablePersistedFlow(
        key = "$PREFIX_GPG_KEY.version",
        storage = storage,
    ) { GpgKeyVersion.default.key }
    val gpgKeyRsaLengthSink = mutablePersistedFlow(
        key = "$PREFIX_GPG_KEY.rsa.length",
        storage = storage,
    ) { GPG_KEY_RSA_LENGTH_DEFAULT }
    val gpgKeyExpiryOptionSink = mutablePersistedFlow(
        key = "$PREFIX_GPG_KEY.expiry.option",
        storage = storage,
    ) { GPG_KEY_EXPIRY_DEFAULT }

    fun currentGpgKeyExpiryDate(timeZone: TimeZone): LocalDate = Clock.System.now()
        .toLocalDateTime(timeZone)
        .date

    val initialGpgKeyExpiryTimeZone = TimeZone.currentSystemDefault()
    val initialGpgKeyExpiryDate = currentGpgKeyExpiryDate(initialGpgKeyExpiryTimeZone)
    val gpgKeyCustomExpiryDateSink = mutablePersistedFlow(
        key = "$PREFIX_GPG_KEY.expiry.custom_date",
        storage = storage,
    ) {
        defaultGpgKeyExpirationDate(initialGpgKeyExpiryDate).toString()
    }
    val gpgKeyNameHandle = textFieldHandle(
        key = "$PREFIX_GPG_KEY.name",
        storage = storage,
    )
    val gpgKeyEmailHandle = textFieldHandle(
        key = "$PREFIX_GPG_KEY.email",
        storage = storage,
    )
    if (gpgKeyEmailHandle.sink.value.text.isEmpty()) {
        gpgKeyEmailHandle.setText(
            getUserEmailDefaultIo.attempt().bind().getOrNull().orEmpty()
        )
    }

    // Persisted generator settings can outlive their selected date. Normalize an
    // invalid or elapsed value immediately so the filter and generated key agree.
    //
    // TODO: Do not consume the `gpgKeyCustomExpiryDateSink` directly, as it might have
    //  an outdated custom date set. Instead consume a flow with a pair of custom and normalized
    //  date so we can show an error on the UI if that date is now invalid.
    val normalizedGpgKeyCustomExpiryDate = normalizeGpgKeyCustomExpiryDate(
        rawDate = gpgKeyCustomExpiryDateSink.value,
        currentDate = initialGpgKeyExpiryDate,
    )
    if (gpgKeyCustomExpiryDateSink.value != normalizedGpgKeyCustomExpiryDate.toString()) {
        gpgKeyCustomExpiryDateSink.value = normalizedGpgKeyCustomExpiryDate.toString()
    }

    fun gpgKeyExpiry(
        rawOption: String,
        rawCustomDate: String,
    ): GpgKeyExpiry {
        val preset = GpgKeyExpiryPreset.getOrDefault(rawOption)
        val customDate = if (preset == GpgKeyExpiryPreset.Custom) {
            val timeZone = TimeZone.currentSystemDefault()
            normalizeGpgKeyCustomExpiryDate(
                rawDate = rawCustomDate,
                currentDate = currentGpgKeyExpiryDate(timeZone),
            )
        } else {
            null
        }
        return preset.toPolicy(customDate)
            ?: GpgKeyExpiry.default
    }

    fun selectCustomGpgKeyExpiryDate() {
        val timeZone = TimeZone.currentSystemDefault()
        val today = currentGpgKeyExpiryDate(timeZone)
        val selectableDates = gpgKeyExpirationDateRange(
            currentDate = today,
            maximumDate = today.plus(100, DateTimeUnit.YEAR),
        ) ?: return
        val current = normalizeGpgKeyCustomExpiryDate(
            rawDate = gpgKeyCustomExpiryDateSink.value,
            currentDate = today,
        )
        val intent = createDateDayPickerDialogIntent(
            args = DateDayPickerRoute.Args(
                initialDate = current,
                selectableDates = selectableDates,
            ),
        ) { date ->
            gpgKeyCustomExpiryDateSink.value = date.toString()
            gpgKeyExpiryOptionSink.value = GpgKeyExpiryPreset.Custom.key
        }
        navigate(intent)
    }

    suspend fun keyPairTypeFilterItem(
        config: KeyPairConfig,
        onSelect: (String) -> Unit,
    ): GeneratorState.Filter.Item.Enum.Model {
        val keyType = when (config) {
            is KeyPairConfig.Ecdsa -> KEY_PAIR_TYPE_ECDSA
            is KeyPairConfig.Rsa,
            is KeyPairConfig.Ed25519,
            is KeyPairConfig.Mldsa44Ed25519,
                -> config.type.key
        }
        val dropdown = buildContextItems {
            section {
                keyPairTypeOptions.forEach { option ->
                    val selected = keyType == option.key
                    val title = TextHolder.Value(option.title)
                    this += FlatItemAction(
                        id = "generator.keyPairType.${option.key}",
                        title = title,
                        text = option.text,
                        selected = selected,
                        onClick = onSelect
                            .partially1(option.key),
                    )
                }
            }
        }
        val value = keyPairTypeOptions
            .first { option -> option.key == keyType }
            .title
        return GeneratorState.Filter.Item.Enum.Model(
            value = value,
            dropdown = dropdown,
        )
    }

    fun keyPairEcdsaCurveFilterItem(
        curve: KeyPairGenerator.EcdsaCurve,
        onSelect: (String) -> Unit,
    ): GeneratorState.Filter.Item.Enum.Model {
        val dropdown = buildContextItems {
            section {
                KeyPairGenerator.EcdsaCurve.entries.forEach { entry ->
                    val selected = entry == curve
                    this += FlatItemAction(
                        id = "generator.keyPairEcdsaCurve.${entry.key}",
                        title = TextHolder.Value(entry.title),
                        selected = selected,
                        onClick = onSelect
                            .partially1(entry.key),
                    )
                }
            }
        }
        return GeneratorState.Filter.Item.Enum.Model(
            value = curve.title,
            dropdown = dropdown,
        )
    }

    suspend fun keyPairRsaLengthFilterItem(
        keyType: String,
        onSelect: (String) -> Unit,
    ): GeneratorState.Filter.Item.Enum.Model {
        val dropdown = buildContextItems {
            section {
                KeyPairGenerator.RsaLength.entries.forEach { entityLength ->
                    val length = entityLength.size.toString()
                    val selected = length == keyType
                    val title = translate(Res.string.generator_key_length_item, length)
                    this += FlatItemAction(
                        id = "generator.keyPairRsaLength.$length",
                        title = TextHolder.Value(title),
                        selected = selected,
                        onClick = onSelect
                            .partially1(length),
                    )
                }
            }
        }
        val title = translate(Res.string.generator_key_length_item, keyType)
        return GeneratorState.Filter.Item.Enum.Model(
            value = title,
            dropdown = dropdown,
        )
    }

    suspend fun gpgKeyTypeFilterItem(
        keyType: String?,
        onSelect: (String) -> Unit,
    ): GeneratorState.Filter.Item.Enum.Model {
        val dropdown = buildContextItems {
            section {
                GpgKeyConfig.Type.entries.forEach { type ->
                    val selected = keyType == type.key
                    this += FlatItemAction(
                        id = "generator.gpgKeyType.${type.key}",
                        title = TextHolder.Value(type.title),
                        text = type.shortDescription,
                        selected = selected,
                        onClick = onSelect
                            .partially1(type.key),
                    )
                }
            }
        }
        return GeneratorState.Filter.Item.Enum.Model(
            value = GpgKeyConfig.Type.getOrDefault(keyType).title,
            dropdown = dropdown,
        )
    }

    suspend fun gpgKeyVersionFilterItem(
        version: GpgKeyVersion,
    ): GeneratorState.Filter.Item.Enum.Model {
        suspend fun title(value: GpgKeyVersion) = translate(
            when (value) {
                GpgKeyVersion.V4 -> Res.string.gpg_key_version_v4
                GpgKeyVersion.V6 -> Res.string.gpg_key_version_v6
            },
        )
        return GeneratorState.Filter.Item.Enum.Model(
            value = title(version),
            dropdown = buildContextItems {
                section {
                    GpgKeyVersion.entries.forEach { value ->
                        this += FlatItemAction(
                            id = "generator.gpgKeyVersion.${value.key}",
                            title = TextHolder.Value(title(value)),
                            text = when (value) {
                                GpgKeyVersion.V4 -> Res.string.gpg_key_version_v4_note
                                GpgKeyVersion.V6 -> Res.string.gpg_key_version_v6_note
                            }.wrap(),
                            selected = value == version,
                            onClick = { gpgKeyVersionSink.value = value.key },
                        )
                    }
                }
            },
        )
    }

    suspend fun gpgKeyRsaLengthFilterItem(
        keyType: String,
        onSelect: (String) -> Unit,
    ): GeneratorState.Filter.Item.Enum.Model {
        val dropdown = buildContextItems {
            section {
                GpgKeyConfig.RsaLength.entries.forEach { entityLength ->
                    val length = entityLength.size.toString()
                    val selected = length == keyType
                    val title = translate(Res.string.generator_key_length_item, length)
                    this += FlatItemAction(
                        id = "generator.gpgKeyRsaLength.$length",
                        title = TextHolder.Value(title),
                        selected = selected,
                        onClick = onSelect
                            .partially1(length),
                    )
                }
            }
        }
        val title = translate(Res.string.generator_key_length_item, keyType)
        return GeneratorState.Filter.Item.Enum.Model(
            value = title,
            dropdown = dropdown,
        )
    }

    suspend fun gpgKeyExpiryFilterItem(
        rawOption: String,
        rawCustomDate: String,
    ): GeneratorState.Filter.Item.Enum.Model {
        val option = GpgKeyExpiryPreset.getOrDefault(rawOption)

        suspend fun title(item: GpgKeyExpiryPreset): String = translate(item.titleResource())

        val dropdown = buildContextItems {
            section {
                GpgKeyExpiryPreset.entries.forEach { item ->
                    val itemTitle = title(item)
                    this += FlatItemAction(
                        id = "generator.gpgKeyExpiry.${item.key}",
                        title = TextHolder.Value(itemTitle),
                        selected = item == option,
                        onClick = if (item == GpgKeyExpiryPreset.Custom) {
                            ::selectCustomGpgKeyExpiryDate
                        } else {
                            gpgKeyExpiryOptionSink::value::set
                                .partially1(item.key)
                        },
                    )
                }
            }
        }
        val value = title(option).let { title ->
            if (option == GpgKeyExpiryPreset.Custom) {
                val customDateTitle = runCatching { LocalDate.parse(rawCustomDate) }
                    .getOrNull()
                    ?.let(dateFormatter::formatDateMedium)
                    ?: rawCustomDate
                "$title · $customDateTitle"
            } else {
                title
            }
        }
        return GeneratorState.Filter.Item.Enum.Model(
            value = value,
            dropdown = dropdown,
        )
    }

    // Should never be used, as the value config
    // makes little to no sense for a generator screen.
    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.Value,
    ): GeneratorState.Filter {
        return GeneratorState.Filter(
            tip = null,
            length = null,
            items = persistentListOf(),
        )
    }

    val passphraseFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_passphrase_note),
        onLearnMore = {
            val url = "https://xkcd.com/936/"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
        onHide = ::hideTip,
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.Passphrase,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSPHRASE.capitalize",
                icon = KeyguardIcons.FormatLetterCaseUpper,
                title = translate(Res.string.generator_passphrase_capitalize_title),
                model = SwitchFieldModel(
                    checked = config.capitalize,
                    onChange = passphraseCapitalizeSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSPHRASE.include_number",
                icon = KeyguardIcons.Numeric,
                title = translate(Res.string.generator_passphrase_number_title),
                model = SwitchFieldModel(
                    checked = config.includeNumber,
                    onChange = passphraseIncludeNumberSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Enum(
                key = "$PREFIX_PASSPHRASE.wordlist",
                title = translate(Res.string.generator_passphrase_wordlist_title),
                icon = Icons.Outlined.KeyguardWordlist,
                model = wordlistFilterItem(
                    wordlistId = config.wordlistId,
                    wordlists = config.wordlists,
                    onSelect = passphraseWordlistIdSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Section(
                key = "$PREFIX_PASSPHRASE.section1",
            ),
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_PASSPHRASE.delimiter",
                title = translate(Res.string.generator_passphrase_delimiter_title),
                model = passphraseDelimiterHandle.toModel(),
            ),
        )
        return GeneratorState.Filter(
            tip = passphraseFilterTip,
            length = GeneratorState.Filter.Length(
                value = config.length,
                min = PASSPHRASE_LENGTH_MIN,
                max = PASSPHRASE_LENGTH_MAX,
                onChange = passphraseLengthSink::value::set
                    .compose { it.toLong() },
            ),
            items = items,
        )
    }

    val pinCodeFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_pin_code_note),
        onLearnMore = {
            val url =
                "https://www.abc.net.au/news/2025-01-28/almost-one-in-ten-people-use-the-same-four-digit-pin/103946842"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
        onHide = ::hideTip,
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.PinCode,
    ): GeneratorState.Filter {
        return GeneratorState.Filter(
            tip = pinCodeFilterTip,
            length = GeneratorState.Filter.Length(
                value = config.length,
                min = PIN_CODE_LENGTH_MIN,
                max = PIN_CODE_LENGTH_MAX,
                onChange = pinCodeLengthSink::value::set
                    .compose { it.toLong() },
            ),
            items = persistentListOf(),
        )
    }

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.Username,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_USERNAME.capitalize",
                icon = KeyguardIcons.FormatLetterCaseUpper,
                title = translate(Res.string.generator_username_capitalize_title),
                model = SwitchFieldModel(
                    checked = config.capitalize,
                    onChange = usernameCapitalizeSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_USERNAME.include_number",
                icon = KeyguardIcons.Numeric,
                title = translate(Res.string.generator_username_number_title),
                model = SwitchFieldModel(
                    checked = config.includeNumber,
                    onChange = usernameIncludeNumberSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Enum(
                key = "$PREFIX_USERNAME.wordlist",
                title = translate(Res.string.generator_username_wordlist_title),
                icon = Icons.Outlined.KeyguardWordlist,
                model = wordlistFilterItem(
                    wordlistId = config.wordlistId,
                    wordlists = config.wordlists,
                    onSelect = usernameWordlistIdSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Section(
                key = "$PREFIX_USERNAME.section1",
            ),
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_USERNAME.custom_word",
                title = translate(Res.string.generator_username_custom_word_title),
                model = usernameCustomWordHandle.toModel(),
            ),
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_USERNAME.delimiter",
                title = translate(Res.string.generator_username_delimiter_title),
                model = usernameDelimiterHandle.toModel(),
            ),
        )
        return GeneratorState.Filter(
            tip = null,
            length = GeneratorState.Filter.Length(
                value = config.length,
                min = USERNAME_LENGTH_MIN,
                max = USERNAME_LENGTH_MAX,
                onChange = usernameLengthSink::value::set
                    .compose { it.toLong() },
            ),
            items = items,
        )
    }

    val passwordFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_password_note, 16),
        onHide = ::hideTip,
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.Password,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSWORD.include_numbers",
                icon = KeyguardIcons.Numeric,
                title = translate(Res.string.generator_password_numbers_title),
                model = SwitchFieldModel(
                    checked = config.includeNumbers,
                    onChange = passwordIncludeNumbersSink::value::set,
                ),
                counter = IntFieldModel(
                    number = config.includeNumbersMin
                        .coerceAtMost(config.length.toLong()),
                    min = 1L,
                    max = config.length.toLong(),
                    onChange = passwordIncludeNumbersMinSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSWORD.include_symbols",
                icon = KeyguardIcons.Symbol,
                title = translate(Res.string.generator_password_symbols_title),
                text = """!"#$%&'()*+-./:;<=>?@[\]^_`{|}~""",
                model = SwitchFieldModel(
                    checked = config.includeSymbols,
                    onChange = passwordIncludeSymbolsSink::value::set,
                ),
                counter = IntFieldModel(
                    number = config.includeSymbolsMin
                        .coerceAtMost(config.length.toLong()),
                    min = 1L,
                    max = config.length.toLong(),
                    onChange = passwordIncludeSymbolsMinSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSWORD.include_uppercase_chars",
                icon = KeyguardIcons.FormatLetterCaseUpper,
                title = translate(Res.string.generator_password_uppercase_letters_title),
                model = SwitchFieldModel(
                    checked = config.includeUppercaseCharacters,
                    onChange = passwordIncludeUppercaseCharactersSink::value::set,
                ),
                counter = IntFieldModel(
                    number = config.includeUppercaseCharactersMin
                        .coerceAtMost(config.length.toLong()),
                    min = 1L,
                    max = config.length.toLong(),
                    onChange = passwordIncludeUppercaseCharactersMinSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSWORD.include_lowercase_chars",
                icon = KeyguardIcons.FormatLetterCaseLower,
                title = translate(Res.string.generator_password_lowercase_letters_title),
                model = SwitchFieldModel(
                    checked = config.includeLowercaseCharacters,
                    onChange = passwordIncludeLowercaseCharactersSink::value::set,
                ),
                counter = IntFieldModel(
                    number = config.includeLowercaseCharactersMin
                        .coerceAtMost(config.length.toLong()),
                    min = 1L,
                    max = config.length.toLong(),
                    onChange = passwordIncludeLowercaseCharactersMinSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Section(
                key = "$PREFIX_PASSWORD.exclude",
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSWORD.exclude_similar_chars",
                title = translate(Res.string.generator_password_exclude_similar_symbols_title),
                text = "il|1Lo0O",
                model = SwitchFieldModel(
                    checked = config.excludeSimilarCharacters,
                    onChange = passwordExcludeSimilarCharactersSink::value::set,
                ),
            ),
            GeneratorState.Filter.Item.Switch(
                key = "$PREFIX_PASSWORD.exclude_ambiguous_chars",
                title = translate(Res.string.generator_password_exclude_ambiguous_symbols_title),
                text = """{}[]()/\'"`~,;:.<>""",
                model = SwitchFieldModel(
                    checked = config.excludeAmbiguousCharacters,
                    onChange = passwordExcludeAmbiguousCharactersSink::value::set,
                ),
            ),
        )
        return GeneratorState.Filter(
            tip = passwordFilterTip,
            length = GeneratorState.Filter.Length(
                value = config.length,
                min = PASSWORD_LENGTH_MIN,
                max = PASSWORD_LENGTH_MAX,
                onChange = passwordLengthSink::value::set
                    .compose { it.toLong() },
            ),
            items = items,
        )
    }

    val catchAllEmailFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_email_catch_all_note),
        onHide = ::hideTip,
    )

    fun onOpenHistory() {
        val route = GeneratorHistoryRoute
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    suspend fun translateInputError(
        error: GeneratorInputError?,
    ): String? = when (error) {
        null -> null
        GeneratorInputError.EMPTY ->
            translate(Res.string.error_must_not_be_empty)

        GeneratorInputError.PUBLIC_DOMAIN ->
            translate(Res.string.error_must_be_custom_domain)

        GeneratorInputError.INVALID_DOMAIN ->
            translate(Res.string.error_invalid_domain)

        GeneratorInputError.INVALID_EMAIL ->
            translate(Res.string.error_invalid_email)

        GeneratorInputError.RESERVED_CHARS ->
            translate(
                Res.string.error_must_not_contain_chars,
                GPG_KEY_NAME_RESERVED_CHARS.toList().joinToString(separator = " "),
            )
    }

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.EmailCatchAll,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_EMAIL_CATCH_ALL.domain",
                title = translate(Res.string.generator_email_catch_all_domain_title),
                icon = Icons.Outlined.Domain,
                model = emailCatchAllDomainHandle.toModel(
                    hint = "example.com",
                    error = translateInputError(config.validateDomain()),
                ),
            ),
        )
        val length = when (val payload = config.payload) {
            is PasswordGeneratorConfigBuilder2.EmailPayload.Value -> null
            is PasswordGeneratorConfigBuilder2.EmailPayload.RandomlyGenerated -> {
                GeneratorState.Filter.Length(
                    value = payload.length,
                    min = EMAIL_CATCH_ALL_LENGTH_MIN,
                    max = EMAIL_CATCH_ALL_LENGTH_MAX,
                    onChange = emailCatchAllLengthSink::value::set
                        .compose { it.toLong() },
                )
            }
        }
        return GeneratorState.Filter(
            tip = catchAllEmailFilterTip,
            length = length,
            items = items,
        )
    }

    val emailPlusAddressingFilterTip = GeneratorState.Filter.Tip(
        text = translate(
            Res.string.generator_email_plus_addressing_note,
            "username+abc@example.com",
        ),
        onHide = ::hideTip,
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.EmailPlusAddressing,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_EMAIL_PLUS_ADDRESSING.email",
                title = translate(Res.string.generator_email_plus_addressing_email_title),
                icon = Icons.Outlined.Email,
                model = emailPlusAddressingEmailHandle.toModel(
                    hint = PLACEHOLDER_EMAIL,
                    error = translateInputError(config.validateEmail()),
                ),
            ),
        )
        val length = when (val payload = config.payload) {
            is PasswordGeneratorConfigBuilder2.EmailPayload.Value -> null
            is PasswordGeneratorConfigBuilder2.EmailPayload.RandomlyGenerated -> {
                GeneratorState.Filter.Length(
                    value = payload.length,
                    min = EMAIL_PLUS_ADDRESSING_LENGTH_MIN,
                    max = EMAIL_PLUS_ADDRESSING_LENGTH_MAX,
                    onChange = emailPlusAddressingLengthSink::value::set
                        .compose { it.toLong() },
                )
            }
        }
        return GeneratorState.Filter(
            tip = emailPlusAddressingFilterTip,
            length = length,
            items = items,
        )
    }

    val emailSubdomainAddressingFilterTip = GeneratorState.Filter.Tip(
        text = translate(
            Res.string.generator_email_subdomain_addressing_note,
            "username@abc.example.com",
        ),
        onHide = ::hideTip,
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.EmailSubdomainAddressing,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_EMAIL_SUBDOMAIN_ADDRESSING.email",
                title = translate(Res.string.generator_email_subdomain_addressing_email_title),
                icon = Icons.Outlined.Email,
                model = emailSubdomainAddressingEmailHandle.toModel(
                    hint = PLACEHOLDER_EMAIL,
                    error = translateInputError(config.validateEmail()),
                ),
            ),
        )
        val length = when (val payload = config.payload) {
            is PasswordGeneratorConfigBuilder2.EmailPayload.Value -> null
            is PasswordGeneratorConfigBuilder2.EmailPayload.RandomlyGenerated -> {
                GeneratorState.Filter.Length(
                    value = payload.length,
                    min = EMAIL_SUBDOMAIN_ADDRESSING_LENGTH_MIN,
                    max = EMAIL_SUBDOMAIN_ADDRESSING_LENGTH_MAX,
                    onChange = emailSubdomainAddressingLengthSink::value::set
                        .compose { it.toLong() },
                )
            }
        }
        return GeneratorState.Filter(
            tip = emailSubdomainAddressingFilterTip,
            length = length,
            items = items,
        )
    }

    fun createFilter(
        config: PasswordGeneratorConfigBuilder2.EmailRelay,
    ): GeneratorState.Filter {
        val items = persistentListOf<GeneratorState.Filter.Item>(
        )
        return GeneratorState.Filter(
            tip = null,
            length = null,
            items = items,
        )
    }

    val keyPairRsaFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_key_rsa_note),
        onHide = ::hideTip,
        onLearnMore = {
            val url = "https://en.wikipedia.org/wiki/RSA_(cryptosystem)"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
    )
    val keyPairEd25519FilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_key_ed25519_note),
        onHide = ::hideTip,
        onLearnMore = {
            val url = "https://en.wikipedia.org/wiki/EdDSA#Ed25519"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
    )
    val keyPairMldsa44Ed25519FilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_key_mldsa44_ed25519_note),
        onHide = ::hideTip,
        onLearnMore = {
            val url = "https://datatracker.ietf.org/doc/draft-ietf-sshm-composite-sigs/"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
    )
    val keyPairEcdsaFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_key_ecdsa_note),
        onHide = ::hideTip,
        onLearnMore = {
            val url = "https://en.wikipedia.org/wiki/Elliptic_Curve_Digital_Signature_Algorithm"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.KeyPair,
    ): GeneratorState.Filter {
        val tip = when (config.config) {
            is KeyPairConfig.Rsa -> keyPairRsaFilterTip
            is KeyPairConfig.Ed25519 -> keyPairEd25519FilterTip
            is KeyPairConfig.Mldsa44Ed25519 -> keyPairMldsa44Ed25519FilterTip
            is KeyPairConfig.Ecdsa -> keyPairEcdsaFilterTip
        }

        val items = mutableListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Enum(
                key = "$PREFIX_KEY_PAIR.type",
                icon = Icons.Outlined.Key,
                title = translate(Res.string.key_type),
                model = keyPairTypeFilterItem(
                    config = config.config,
                    onSelect = keyPairTypeSink::value::set,
                ),
            ),
        )
        when (val cfg = config.config) {
            is KeyPairConfig.Rsa -> {
                items += GeneratorState.Filter.Item.Enum(
                    key = "$PREFIX_KEY_PAIR.rsa.length",
                    title = translate(Res.string.generator_key_length_title),
                    model = keyPairRsaLengthFilterItem(
                        keyType = cfg.length.size.toString(),
                        onSelect = keyPairRsaLengthSink::value::set,
                    ),
                )
            }

            is KeyPairConfig.Ecdsa -> {
                items += GeneratorState.Filter.Item.Enum(
                    key = "$PREFIX_KEY_PAIR.ecdsa.curve",
                    title = translate(Res.string.generator_key_curve_title),
                    model = keyPairEcdsaCurveFilterItem(
                        curve = cfg.curve,
                        onSelect = keyPairEcdsaCurveSink::value::set,
                    ),
                )
            }

            is KeyPairConfig.Ed25519,
            is KeyPairConfig.Mldsa44Ed25519,
                -> {
                // Do nothing
            }
        }
        return GeneratorState.Filter(
            tip = tip,
            length = null,
            items = items.toPersistentList(),
        )
    }

    val gpgKeyModernFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_gpg_key_modern_note),
        onHide = ::hideTip,
    )
    val gpgKeyMlDsa65MlKem768FilterTip = GeneratorState.Filter.Tip(
        text = translate(
            Res.string.generator_gpg_key_rfc9980_note,
            "ML-DSA-65+Ed25519",
            "ML-KEM-768+X25519",
        ),
        onHide = ::hideTip,
    )
    val gpgKeyRsaFilterTip = GeneratorState.Filter.Tip(
        text = translate(Res.string.generator_gpg_key_rsa_note),
        onHide = ::hideTip,
        onLearnMore = {
            val url = "https://en.wikipedia.org/wiki/RSA_(cryptosystem)"
            val intent = NavigationIntent.NavigateToBrowser(url)
            navigate(intent)
        },
    )

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2.GpgKey,
    ): GeneratorState.Filter {
        val tip = when (config.config) {
            is GpgKeyConfig.Modern -> gpgKeyModernFilterTip
            is GpgKeyConfig.Rsa -> gpgKeyRsaFilterTip
            is GpgKeyConfig.MlDsa65MlKem768 -> gpgKeyMlDsa65MlKem768FilterTip
        }

        val items = mutableListOf<GeneratorState.Filter.Item>(
            GeneratorState.Filter.Item.Enum(
                key = "$PREFIX_GPG_KEY.type",
                icon = Icons.Outlined.KeyguardGpgKey,
                title = translate(Res.string.key_type),
                model = gpgKeyTypeFilterItem(
                    keyType = config.config.type.key,
                    onSelect = gpgKeyTypeSink::value::set,
                ),
            ),
        )
        // The generated ML-DSA certificate must be v6 (RFC 9980 section 3.5).
        if (config.config !is GpgKeyConfig.MlDsa65MlKem768) {
            items += GeneratorState.Filter.Item.Enum(
                key = "$PREFIX_GPG_KEY.version",
                icon = Icons.Outlined.KeyguardGpgKey,
                title = translate(Res.string.gpg_key_version_title),
                model = gpgKeyVersionFilterItem(config.config.version),
            )
        }
        items += listOf(
            GeneratorState.Filter.Item.Enum(
                key = "$PREFIX_GPG_KEY.expiry",
                icon = Icons.Outlined.CalendarMonth,
                title = translate(Res.string.gpg_key_expiry_title),
                model = gpgKeyExpiryFilterItem(
                    rawOption = gpgKeyExpiryOptionSink.value,
                    rawCustomDate = gpgKeyCustomExpiryDateSink.value,
                ),
            ),
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_GPG_KEY.name",
                title = translate(Res.string.generator_gpg_key_name_title),
                icon = Icons.Outlined.AccountBox,
                model = gpgKeyNameHandle.toModel(
                    error = translateInputError(config.validateName()),
                ),
            ),
            GeneratorState.Filter.Item.Text(
                key = "$PREFIX_GPG_KEY.email",
                title = translate(Res.string.generator_gpg_key_email_title),
                icon = Icons.Outlined.Email,
                model = gpgKeyEmailHandle.toModel(
                    hint = PLACEHOLDER_EMAIL,
                    error = translateInputError(config.validateEmail()),
                ),
            ),
        )
        when (val cfg = config.config) {
            is GpgKeyConfig.Modern,
            is GpgKeyConfig.MlDsa65MlKem768,
                -> {
                // Do nothing
            }

            is GpgKeyConfig.Rsa -> {
                items += GeneratorState.Filter.Item.Enum(
                    key = "$PREFIX_GPG_KEY.rsa.length",
                    title = translate(Res.string.generator_key_length_title),
                    model = gpgKeyRsaLengthFilterItem(
                        keyType = cfg.length.size.toString(),
                        onSelect = gpgKeyRsaLengthSink::value::set,
                    ),
                )
            }
        }
        return GeneratorState.Filter(
            tip = tip,
            length = null,
            items = items.toPersistentList(),
        )
    }

    suspend fun createFilter(
        config: PasswordGeneratorConfigBuilder2,
    ) = when (config) {
        is PasswordGeneratorConfigBuilder2.Value -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.Password -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.Passphrase -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.PinCode -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.Username -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.EmailCatchAll -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.EmailPlusAddressing -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.EmailSubdomainAddressing -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.EmailRelay -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.KeyPair -> createFilter(config)
        is PasswordGeneratorConfigBuilder2.GpgKey -> createFilter(config)
    }

    fun createLoginWithUsername(
        username: String,
    ) {
        val type = DSecret.Type.Login
        val route = LeAddRoute(
            args = AddRoute.Args(
                type = type,
                username = username,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    fun createLoginWithPassword(
        password: String,
    ) {
        val type = DSecret.Type.Login
        val route = LeAddRoute(
            args = AddRoute.Args(
                type = type,
                password = password,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    fun createSshKeyWithKeyPair(
        keyPair: KeyPair,
    ) {
        val type = DSecret.Type.SshKey
        val route = LeAddRoute(
            args = AddRoute.Args(
                type = type,
                keyPair = keyPair,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    fun createGpgKeyWithKey(
        gpgKey: GeneratedGpgKey,
    ) {
        val type = DSecret.Type.GpgKey
        val name = gpgKey.userId
            .substringBefore('<')
            .trim()
            .ifBlank { gpgKey.fingerprint.gpgKeyIdFromFingerprintOrNull() ?: gpgKey.fingerprint }
        val route = LeAddRoute(
            args = AddRoute.Args(
                type = type,
                name = name,
                gpgKey = gpgKey,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    val refreshValueSink = EventFlow<String>()
    val refreshValue: () -> Unit = {
        val eventId = cryptoGenerator.uuid()
        refreshValueSink.emit(eventId)
    }

    val configBuilderFlow = typeFlow
        .flatMapLatest { type ->
            when (type) {
                is GeneratorType2.Password -> combine<Any?, PasswordGeneratorConfigBuilder2.Password>(
                    passwordLengthSink,
                    passwordIncludeUppercaseCharactersSink,
                    passwordIncludeLowercaseCharactersSink,
                    passwordIncludeNumbersSink,
                    passwordIncludeSymbolsSink,
                    passwordExcludeSimilarCharactersSink,
                    passwordExcludeAmbiguousCharactersSink,
                    passwordIncludeNumbersMinSink,
                    passwordIncludeSymbolsMinSink,
                    passwordIncludeUppercaseCharactersMinSink,
                    passwordIncludeLowercaseCharactersMinSink,
                ) { array ->
                    val length = array[0] as Long
                    val includeUppercaseCharacters = array[1] as Boolean
                    val includeLowercaseCharacters = array[2] as Boolean
                    val includeNumbers = array[3] as Boolean
                    val includeSymbols = array[4] as Boolean
                    val excludeSimilarCharacters = array[5] as Boolean
                    val excludeAmbiguousCharacters = array[6] as Boolean
                    val includeNumbersMin = array[7] as Long
                    val includeSymbolsMin = array[8] as Long
                    val includeUppercaseCharactersMin = array[9] as Long
                    val includeLowercaseCharactersMin = array[10] as Long
                    PasswordGeneratorConfigBuilder2.Password(
                        length = length.toInt(),
                        includeUppercaseCharacters = includeUppercaseCharacters,
                        includeUppercaseCharactersMin = includeUppercaseCharactersMin,
                        includeLowercaseCharacters = includeLowercaseCharacters,
                        includeLowercaseCharactersMin = includeLowercaseCharactersMin,
                        includeNumbers = includeNumbers,
                        includeNumbersMin = includeNumbersMin,
                        includeSymbols = includeSymbols,
                        includeSymbolsMin = includeSymbolsMin,
                        excludeSimilarCharacters = excludeSimilarCharacters,
                        excludeAmbiguousCharacters = excludeAmbiguousCharacters,
                    )
                }

                is GeneratorType2.Passphrase -> combine(
                    passphraseLengthSink,
                    passphraseDelimiterHandle.sink.map { it.text },
                    passphraseCapitalizeSink,
                    passphraseIncludeNumberSink,
                    passphraseWordlistFlow,
                    customWordlistsFlow,
                ) { array ->
                    val length = array[0] as Long
                    val delimiter = array[1] as String
                    val capitalize = array[2] as Boolean
                    val includeNumber = array[3] as Boolean
                    val wordlist = array[4] as WordlistResult?
                    val wordlists = array[5] as List<DGeneratorWordlist>
                    PasswordGeneratorConfigBuilder2.Passphrase(
                        length = length.toInt(),
                        delimiter = delimiter,
                        capitalize = capitalize,
                        includeNumber = includeNumber,
                        customWord = "",
                        wordlistId = wordlist?.id,
                        wordlists = wordlists,
                        wordlist = wordlist?.words,
                    )
                }

                is GeneratorType2.PinCode -> combine(
                    pinCodeLengthSink,
                ) { array ->
                    val length = array[0] as Long
                    PasswordGeneratorConfigBuilder2.PinCode(
                        length = length.toInt(),
                    )
                }

                is GeneratorType2.Username -> combine(
                    usernameLengthSink,
                    usernameDelimiterHandle.sink.map { it.text },
                    usernameCapitalizeSink,
                    usernameIncludeNumberSink,
                    usernameCustomWordHandle.sink.map { it.text },
                    usernameWordlistFlow,
                    customWordlistsFlow,
                ) { array ->
                    val length = array[0] as Long
                    val delimiter = array[1] as String
                    val capitalize = array[2] as Boolean
                    val includeNumber = array[3] as Boolean
                    val customWord = array[4] as String
                    val wordlist = array[5] as WordlistResult?
                    val wordlists = array[6] as List<DGeneratorWordlist>
                    PasswordGeneratorConfigBuilder2.Username(
                        length = length.toInt(),
                        delimiter = delimiter,
                        capitalize = capitalize,
                        includeNumber = includeNumber,
                        customWord = customWord,
                        wordlistId = wordlist?.id,
                        wordlists = wordlists,
                        wordlist = wordlist?.words,
                    )
                }

                is GeneratorType2.EmailCatchAll -> combine(
                    emailCatchAllLengthSink,
                    emailCatchAllDomainHandle.sink.map { it.text },
                ) { length, domain ->
                    PasswordGeneratorConfigBuilder2.EmailCatchAll(
                        payload = PasswordGeneratorConfigBuilder2.EmailPayload.RandomlyGenerated(
                            length = length.toInt(),
                        ),
                        domain = domain,
                    )
                }

                is GeneratorType2.EmailPlusAddressing -> combine(
                    emailPlusAddressingLengthSink,
                    emailPlusAddressingEmailHandle.sink.map { it.text },
                ) { length, email ->
                    PasswordGeneratorConfigBuilder2.EmailPlusAddressing(
                        payload = PasswordGeneratorConfigBuilder2.EmailPayload.RandomlyGenerated(
                            length = length.toInt(),
                        ),
                        email = email,
                    )
                }

                is GeneratorType2.EmailSubdomainAddressing -> combine(
                    emailSubdomainAddressingLengthSink,
                    emailSubdomainAddressingEmailHandle.sink.map { it.text },
                ) { length, email ->
                    PasswordGeneratorConfigBuilder2.EmailSubdomainAddressing(
                        payload = PasswordGeneratorConfigBuilder2.EmailPayload.RandomlyGenerated(
                            length = length.toInt(),
                        ),
                        email = email,
                    )
                }

                is GeneratorType2.EmailRelay -> flow<PasswordGeneratorConfigBuilder2> {
                    val m = PasswordGeneratorConfigBuilder2.EmailRelay(
                        emailRelay = type.emailRelay,
                        config = type.config,
                    )
                    emit(m)
                }

                is GeneratorType2.SshKey -> keyPairTypeSink
                    .flatMapLatest { keyPairType ->
                        // `null` is ECDSA, whose curve has a setting of its own.
                        val type = if (keyPairType != KEY_PAIR_TYPE_ECDSA) {
                            KeyPair.Type.getOrDefault(keyPairType)
                        } else {
                            null
                        }
                        val config = when (type) {
                            KeyPair.Type.RSA -> return@flatMapLatest keyPairRsaLengthSink
                                .map { rawLength ->
                                    val length = KeyPairGenerator.RsaLength.getOrDefault(rawLength)
                                    val config = KeyPairConfig.Rsa(length)
                                    PasswordGeneratorConfigBuilder2.KeyPair(
                                        config = config,
                                    )
                                }

                            null,
                            KeyPair.Type.ECDSA_P256,
                            KeyPair.Type.ECDSA_P384,
                            KeyPair.Type.ECDSA_P521,
                                -> return@flatMapLatest keyPairEcdsaCurveSink
                                .map { rawCurve ->
                                    val curve = KeyPairGenerator.EcdsaCurve.getOrDefault(rawCurve)
                                    val config = KeyPairConfig.Ecdsa(curve)
                                    PasswordGeneratorConfigBuilder2.KeyPair(
                                        config = config,
                                    )
                                }

                            KeyPair.Type.ED25519 -> KeyPairConfig.Ed25519
                            KeyPair.Type.MLDSA44_ED25519 -> KeyPairConfig.Mldsa44Ed25519
                        }
                        val model = PasswordGeneratorConfigBuilder2.KeyPair(
                            config = config,
                        )
                        flowOf(model)
                    }

                is GeneratorType2.GpgKey -> gpgKeyTypeSink
                    .combine(gpgKeyVersionSink) { type, version ->
                        type to GpgKeyVersion.getOrDefault(version)
                    }
                    .flatMapLatest { (gpgKeyType, version) ->
                        when (val type = GpgKeyConfig.Type.getOrDefault(gpgKeyType)) {
                            GpgKeyConfig.Type.MODERN,
                            GpgKeyConfig.Type.ML_DSA_65_ML_KEM_768,
                            -> combine(
                                gpgKeyNameHandle.sink,
                                gpgKeyEmailHandle.sink,
                                gpgKeyExpiryOptionSink,
                                gpgKeyCustomExpiryDateSink,
                            ) { name, email, rawExpiryOption, rawCustomExpiryDate ->
                                val userId = buildGpgUserId(
                                    name = name.text,
                                    email = email.text,
                                )
                                val expiry = gpgKeyExpiry(
                                    rawOption = rawExpiryOption,
                                    rawCustomDate = rawCustomExpiryDate,
                                )
                                val config = if (type == GpgKeyConfig.Type.ML_DSA_65_ML_KEM_768) {
                                    GpgKeyConfig.MlDsa65MlKem768(
                                        userId = userId,
                                        expiry = expiry,
                                    )
                                } else {
                                    GpgKeyConfig.Modern(
                                        userId = userId,
                                        version = version,
                                        expiry = expiry,
                                    )
                                }
                                PasswordGeneratorConfigBuilder2.GpgKey(
                                    config = config,
                                    name = name.text,
                                    email = email.text,
                                )
                            }

                            GpgKeyConfig.Type.RSA -> combine(
                                gpgKeyNameHandle.sink,
                                gpgKeyEmailHandle.sink,
                                gpgKeyRsaLengthSink,
                                gpgKeyExpiryOptionSink,
                                gpgKeyCustomExpiryDateSink,
                            ) { name, email, rawLength, rawExpiryOption, rawCustomExpiryDate ->
                                val length = GpgKeyConfig.RsaLength.getOrDefault(rawLength)
                                val userId = buildGpgUserId(
                                    name = name.text,
                                    email = email.text,
                                )
                                PasswordGeneratorConfigBuilder2.GpgKey(
                                    config = GpgKeyConfig.Rsa(
                                        userId = userId,
                                        version = version,
                                        length = length,
                                        expiry = gpgKeyExpiry(
                                            rawOption = rawExpiryOption,
                                            rawCustomDate = rawCustomExpiryDate,
                                        ),
                                    ),
                                    name = name.text,
                                    email = email.text,
                                )
                            }
                        }
                    }
            }.map { it to type }
        }
        .distinctUntilChanged()
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)

    val typesFlow = flowOfGeneratorType(
        typesAllFlow = typesAllFlow,
        typeFlow = typeFlow,
        typeSink = typeSink,
    ).stateIn(appScope)
    val filterFlow = configBuilderFlow
        .combine(tipVisibleSink) { (configBuilder, _), tipVisible ->
            createFilter(configBuilder)
                .let { filter ->
                    if (tipVisible) {
                        filter
                    } else {
                        filter.copy(tip = null)
                    }
                }
        }
        .stateIn(screenScope)
    val passwordTextFlow = configBuilderFlow
        .map { (configBuilder, type) ->
            val config = configBuilder.build()
            val factory = getPassword(generatorContext, config)
                // Do not generate a value while the screen
                // shows a validation error.
                .takeIf { configBuilder.isValid() }
            Triple(config, factory, type)
        }
        .flatMapLatest { (config, factory, type) ->
            val generateOnInit = !config.isExpensive()
            flow {
                if (factory == null) {
                    val data = ValueGenerationEvent.Data(
                        result = null.right(),
                        type = type,
                    )
                    val event = ValueGenerationEvent(
                        id = "",
                        data = Loadable.Ok(data),
                    )
                    emit(event)
                    return@flow
                }

                kotlin.run {
                    val result = GetPasswordResult.Value("")
                        .right()
                    val data = ValueGenerationEvent.Data(
                        result = result,
                        type = type,
                    )
                    val event = ValueGenerationEvent(
                        id = "",
                        data = Loadable.Ok(data),
                    )
                    emit(event)
                }

                refreshValueSink
                    .onStart {
                        if (generateOnInit) {
                            val eventId = cryptoGenerator.uuid()
                            emit(eventId)
                        }
                    }
                    .transformLatest { eventId ->
                        // 1. Emit the loading event, so the app
                        // knows that we are processing a new
                        // event at this moment.
                        kotlin.run {
                            val event = ValueGenerationEvent(
                                id = eventId,
                                data = Loadable.Loading,
                            )
                            emit(event)
                        }

                        // 2. Generate a new data and emit the
                        // result with the same event id.
                        val result = factory
                            .crashlyticsTap()
                            .handleErrorTap { e ->
                                message(e)
                            }
                            .attempt()
                            .bind()
                        val data = ValueGenerationEvent.Data(
                            result = result,
                            type = type,
                        )
                        val event = ValueGenerationEvent(
                            id = eventId,
                            data = Loadable.Ok(data),
                        )
                        emit(event)
                    }
                    .collect(this)
            }
        }
        .flowOn(Dispatchers.Default)
        .shareIn(screenScope, SharingStarted.Lazily, replay = 1)
    val loadingFlow = passwordTextFlow
        .map { event ->
            val loaded = event.data is Loadable.Ok
            GeneratorState.Loading(
                loaded = loaded,
            )
        }
        .stateIn(appScope)
    passwordTextFlow
        .mapNotNull { event ->
            event.data
                .getOrNull()
        }
        .debounce(640L)
        .onEach { data ->
            val type = data.type
            val value = data.result
                .getOrNull()
            if (value != null && value.isValid() && addGeneratorHistory != null) {
                val model = DGeneratorHistory(
                    value = value,
                    createdDate = Clock.System.now(),
                    isPassword = type.password && args.password,
                    isUsername = type.username && args.username,
                    isEmailRelay = type is GeneratorType2.EmailRelay,
                    isSshKey = type is GeneratorType2.SshKey,
                    isGpgKey = type is GeneratorType2.GpgKey,
                )
                addGeneratorHistory(model)
                    .crashlyticsTap()
                    .attempt()
                    .launchIn(appScope)
            }
        }
        .launchIn(screenScope)

    val passwordFlow = combine(
        getCanWrite(),
        (getProfiles?.invoke()?.map { it.isNotEmpty() } ?: flowOf(false)),
        passwordTextFlow
            .mapNotNull { event ->
                event.data
                    .getOrNull()
            },
    ) { canWrite, hasAccounts, (passwordResult, type) ->
        passwordResult.fold(
            ifLeft = { e ->
                GeneratorState.Value(
                    title = null,
                    password = "",
                    source = GetPasswordResult.Value(""),
                    strength = type.password && args.password,
                    length = type.password && args.password,
                    dropdown = persistentListOf(),
                    actions = persistentListOf(),
                    onCopy = null,
                    onRefresh = refreshValue,
                )
            },
            ifRight = { passwordw ->
                if (passwordw == null) {
                    return@fold null
                }

                when (passwordw) {
                    is GetPasswordResult.Value -> {
                        val password = passwordw.value
                        val dropdown = buildContextItems {
                            this += copyItemFactory.FlatItemAction(
                                id = "generator.value.copyPassword",
                                title = Res.string.copy.wrap(),
                                value = password,
                                type = CopyText.Type.PASSWORD,
                            )
                            section {
                                if (canWrite && hasAccounts && type.username) {
                                    this += FlatItemAction(
                                        id = "generator.value.createItemWithUsername",
                                        leading = icon(Icons.Outlined.Add),
                                        title = Res.string.generator_create_item_with_username_title.wrap(),
                                        onClick = ::createLoginWithUsername.partially1(password),
                                    )
                                }
                                if (canWrite && hasAccounts && type.password) {
                                    this += FlatItemAction(
                                        id = "generator.value.createItemWithPassword",
                                        leading = icon(Icons.Outlined.Add),
                                        title = Res.string.generator_create_item_with_password_title.wrap(),
                                        onClick = ::createLoginWithPassword.partially1(password),
                                    )
                                }
                            }
                        }
                        GeneratorState.Value(
                            title = null,
                            password = password,
                            source = passwordw,
                            strength = type.password && args.password &&
                                    type !is GeneratorType2.PinCode,
                            length = type is GeneratorType2.Passphrase ||
                                    type is GeneratorType2.Username,
                            dropdown = if (password.isNotEmpty()) {
                                dropdown
                            } else {
                                persistentListOf()
                            },
                            actions = persistentListOf(),
                            onCopy = if (password.isNotEmpty()) {
                                copyItemFactory::copy
                                    .partially1(password)
                                    .partially1(false)
                                    .partially1(CopyText.Type.PASSWORD)
                            } else {
                                null
                            },
                            onRefresh = refreshValue,
                        )
                    }

                    is GetPasswordResult.AsyncKey -> {
                        val keyPair = passwordw.keyPair
                        val dropdown = buildContextItems {
                            SshKeyActions.addAll(
                                keyPair = keyPair,
                                keyPairExport = keyPairExport,
                                publicKeyExport = publicKeyExport,
                                privateKeyExport = privateKeyExport,
                                copyItemFactory = copyItemFactory,
                            )
                            section {
                                if (canWrite && hasAccounts && type.sshKey) {
                                    this += FlatItemAction(
                                        id = "generator.value.createItemWithSshKey",
                                        leading = icon(Icons.Outlined.Add),
                                        title = Res.string.generator_create_item_with_ssh_key_title.wrap(),
                                        onClick = ::createSshKeyWithKeyPair.partially1(keyPair),
                                    )
                                }
                            }
                        }
                        GeneratorState.Value(
                            title = keyPair.type.title,
                            password = keyPair.publicKey.fingerprint,
                            source = passwordw,
                            strength = false,
                            length = false,
                            dropdown = dropdown,
                            actions = persistentListOf(),
                            onCopy = null,
                            onRefresh = refreshValue,
                        )
                    }

                    is GetPasswordResult.AsyncGpgKey -> {
                        val gpgKey = passwordw.gpgKey
                        val dropdown = buildContextItems {
                            GpgKeyActions.addAll(
                                gpgKey = gpgKey,
                                gpgKeyExport = gpgKeyExport,
                                publicKeyExport = gpgPublicKeyExport,
                                privateKeyExport = gpgPrivateKeyExport,
                                copyItemFactory = copyItemFactory,
                            )
                            section {
                                if (canWrite && hasAccounts && type.gpgKey) {
                                    this += FlatItemAction(
                                        id = "generator.value.createItemWithGpgKey",
                                        leading = icon(Icons.Outlined.Add),
                                        title = Res.string.generator_create_item_with_gpg_key_title.wrap(),
                                        onClick = ::createGpgKeyWithKey.partially1(gpgKey),
                                    )
                                }
                            }
                        }
                        GeneratorState.Value(
                            title = gpgKey.typeLabel,
                            password = gpgKey.fingerprint,
                            source = passwordw,
                            strength = false,
                            length = false,
                            dropdown = dropdown,
                            actions = persistentListOf(),
                            onCopy = null,
                            onRefresh = refreshValue,
                        )
                    }
                }
            },
        )
    }.stateIn(screenScope)
    val optionsStatic = buildContextItems {
        if (getEmailRelays != null) {
            this += EmailRelayListRoute.actionOrNull(
                translator = this@generatorStateProducer,
                navigate = ::navigate,
            )
        }
        if (getWordlists != null) {
            this += WordlistsRoute.actionOrNull(
                translator = this@generatorStateProducer,
                navigate = ::navigate,
            )
        }
    }
    val optionsFlow = tipVisibleSink
        .map { tipVisible ->
            FlatItemAction(
                id = "generator.showTips",
                title = Res.string.generator_show_tips_title.wrap(),
                icon = Icons.Outlined.Info,
                trailing = {
                    Checkbox(
                        checked = tipVisible,
                        onCheckedChange = null,
                    )
                },
                onClick = tipVisibleSink::value::set.partially1(!tipVisible),
            )
        }
        .map { tipVisibilityItem ->
            optionsStatic.add(0, tipVisibilityItem)
        }

    fun <T, R> generateFrom(
        builder: T,
        convert: (T) -> IO<R>,
    ): IO<R> = convert(builder)

    fun generateFromPasswordConfigBuilder(
        context: String? = null,
        type: CopyText.Type,
        builder: PasswordGeneratorConfigBuilder2,
    ): IO<GeneratorState.Suggestion?> = generateFrom(
        builder = builder,
        convert = {
            val config = it.build()
            getPassword(generatorContext, config)
                .map { passwordResult ->
                    val valueResult = passwordResult as? GetPasswordResult.Value
                    valueResult?.value
                }
                .map { password ->
                    password
                        ?: return@map null
                    GeneratorState.Suggestion(
                        length = password.length,
                        context = context,
                        value = password,
                        onCopy = {
                            copyItemFactory.copy(
                                text = password,
                                hidden = false,
                                type = type,
                            )
                        },
                    )
                }
        },
    )

    fun getSuggestionsByBuilders(
        vararg builders: PasswordGeneratorConfigBuilder2,
    ): Flow<ImmutableList<GeneratorState.Suggestion>> {
        return flow {
            val suggestions = builders
                .mapNotNull { builder ->
                    generateFromPasswordConfigBuilder(
                        type = CopyText.Type.PASSWORD,
                        builder = builder,
                    ).attempt().bind().getOrNull()
                }
                .toPersistentList()
            emit(suggestions)
        }
    }

    fun getSuggestionsForPassword(): Flow<ImmutableList<GeneratorState.Suggestion>> {
        return getSuggestionsByBuilders(
            PasswordGeneratorConfigBuilder2.Password(
                length = 24,
                includeSymbols = false,
            ),
            PasswordGeneratorConfigBuilder2.Password(
                length = 24,
            ),
            PasswordGeneratorConfigBuilder2.Password(
                length = 16,
            ),
        )
    }

    fun getSuggestionsForPinCode(): Flow<ImmutableList<GeneratorState.Suggestion>> {
        return getSuggestionsByBuilders(
            PasswordGeneratorConfigBuilder2.PinCode(
                length = 8,
            ),
            PasswordGeneratorConfigBuilder2.PinCode(
                length = 6,
            ),
            PasswordGeneratorConfigBuilder2.PinCode(
                length = 4,
            ),
        )
    }

    fun getSuggestionsForEmail(): Flow<ImmutableList<GeneratorState.Suggestion>> {
        if (getProfiles == null) {
            // If we do not have access to profiles, then
            // just skip this suggestion.
            return flowOf(persistentListOf())
        }

        return getProfiles()
            .map { profiles ->
                val profileLabel = translate(Res.string.account)
                profiles
                    .mapNotNull { profile ->
                        profile.email
                            .takeIf { email -> email.isNotBlank() }
                    }
                    .map { email ->
                        GeneratorState.Suggestion(
                            context = profileLabel,
                            value = email,
                            onCopy = {
                                copyItemFactory.copy(
                                    text = email,
                                    hidden = false,
                                    type = CopyText.Type.EMAIL,
                                )
                            },
                        )
                    }
                    .toPersistentList()
            }
    }

    fun getSuggestionsForEmailCatchAll(): Flow<ImmutableList<GeneratorState.Suggestion>> {
        suspend fun generateOrNull(
            uriHost: String,
            emailDomain: String,
        ) = generateFromPasswordConfigBuilder(
            type = CopyText.Type.EMAIL,
            context = uriHost,
            builder = PasswordGeneratorConfigBuilder2.EmailCatchAll(
                payload = PasswordGeneratorConfigBuilder2.EmailPayload.Value(
                    data = uriHost,
                ),
                domain = emailDomain,
            ),
        ).attempt().bind().getOrNull()

        return combine(
            emailCatchAllDomainHandle.sink.map { it.text },
            webUriContextWordsFlow,
        ) { domain, hosts ->
            hosts
                .mapNotNull { host ->
                    generateOrNull(
                        uriHost = host,
                        emailDomain = domain,
                    )
                }
                .toPersistentList()
        }
    }

    fun getSuggestionsForEmailPlusAddressing(): Flow<ImmutableList<GeneratorState.Suggestion>> {
        suspend fun generateOrNull(
            uriHost: String,
            email: String,
        ) = generateFromPasswordConfigBuilder(
            type = CopyText.Type.EMAIL,
            context = uriHost,
            builder = PasswordGeneratorConfigBuilder2.EmailPlusAddressing(
                payload = PasswordGeneratorConfigBuilder2.EmailPayload.Value(
                    data = uriHost,
                ),
                email = email,
            ),
        ).attempt().bind().getOrNull()

        return combine(
            emailPlusAddressingEmailHandle.sink.map { it.text },
            webUriContextWordsFlow,
        ) { email, hosts ->
            hosts
                .mapNotNull { host ->
                    generateOrNull(
                        uriHost = host,
                        email = email,
                    )
                }
                .toPersistentList()
        }
    }

    fun getSuggestionsForEmailSubdomainAddressing(): Flow<ImmutableList<GeneratorState.Suggestion>> {
        suspend fun generateOrNull(
            uriHost: String,
            email: String,
        ) = generateFromPasswordConfigBuilder(
            type = CopyText.Type.EMAIL,
            context = uriHost,
            builder = PasswordGeneratorConfigBuilder2.EmailSubdomainAddressing(
                payload = PasswordGeneratorConfigBuilder2.EmailPayload.Value(
                    data = uriHost,
                ),
                email = email,
            ),
        ).attempt().bind().getOrNull()

        return combine(
            emailSubdomainAddressingEmailHandle.sink.map { it.text },
            webUriContextWordsFlow,
        ) { email, hosts ->
            hosts
                .mapNotNull { host ->
                    generateOrNull(
                        uriHost = host,
                        email = email,
                    )
                }
                .toPersistentList()
        }
    }

    val suggestionsFlow = typeFlow
        .flatMapLatest { type ->
            val out = mutableListOf<Flow<ImmutableList<GeneratorState.Suggestion>>>()

            // Passwords
            if (type is GeneratorType2.Password) {
                out += getSuggestionsForPassword()
            }
            // PINs
            if (type is GeneratorType2.PinCode) {
                out += getSuggestionsForPinCode()
            }
            // Email: catch all
            if (type is GeneratorType2.EmailCatchAll) {
                out += getSuggestionsForEmailCatchAll()
            }
            // Email: plus addressing
            if (type is GeneratorType2.EmailPlusAddressing) {
                out += getSuggestionsForEmailPlusAddressing()
            }
            // Email: plus addressing
            if (type is GeneratorType2.EmailSubdomainAddressing) {
                out += getSuggestionsForEmailSubdomainAddressing()
            }
            // Usernames
            if (type is GeneratorType2.Username ||
                type is GeneratorType2.EmailCatchAll ||
                type is GeneratorType2.EmailPlusAddressing ||
                type is GeneratorType2.EmailSubdomainAddressing ||
                type is GeneratorType2.EmailRelay
            ) {
                out += getSuggestionsForEmail()
            }

            out
                .combineToList()
                .map { suggestionsNested ->
                    suggestionsNested
                        .flatten()
                        .distinctBy { it.value }
                        .toPersistentList()
                }
        }
        .stateIn(screenScope)

    interceptKeyEvents(
        // Ctrl+C: Copy the current value
        KeyShortcut(
            key = GlobalShortcutKey.C,
            isCtrlPressed = true,
        ) to passwordTextFlow
            .map { passwordEvent ->
                val passwordResult = passwordEvent.data.getOrNull()?.result?.getOrNull()
                    ?: return@map null
                val value = when (passwordResult) {
                    is GetPasswordResult.Value -> {
                        val value = passwordResult.value
                        value
                    }

                    is GetPasswordResult.AsyncKey -> {
                        val value = passwordResult.keyPair.publicKey.fingerprint
                        value
                    }

                    is GetPasswordResult.AsyncGpgKey -> {
                        val value = passwordResult.gpgKey.fingerprint
                        value
                    }
                }
                // lambda
                {
                    copyItemFactory.copy(value, false)
                }
            },
        // Ctrl+R: Re-generate the value
        KeyShortcut(
            key = GlobalShortcutKey.R,
            isCtrlPressed = true,
        ) to flowOf(refreshValue::invoke),
    )

    return optionsFlow
        .map { options ->
            val state = GeneratorState(
                onOpenHistory = ::onOpenHistory
                    .takeIf { addGeneratorHistory != null },
                options = options,
                suggestionsState = suggestionsFlow,
                loadedState = loadingFlow,
                typeState = typesFlow,
                valueState = passwordFlow,
                filterState = filterFlow,
            )
            Loadable.Ok(state)
        }
}

private fun RememberStateFlowScope.flowOfGeneratorType(
    typesAllFlow: Flow<List<GeneratorType2>>,
    typeFlow: Flow<GeneratorType2>,
    typeSink: MutableStateFlow<String>,
): Flow<GeneratorState.Type> {
    fun createEmailRelayAction(
        emailRelay: DGeneratorEmailRelay,
        selected: Boolean,
        onClick: () -> Unit,
    ): FlatItemAction {
        return FlatItemAction(
            id = "generator.type.emailRelay.${emailRelay.id ?: emailRelay.name}",
            leading = {
                val backgroundColor = if (MaterialTheme.colorScheme.isDark) {
                    emailRelay.accentColor.dark
                } else {
                    emailRelay.accentColor.light
                }.toColor()
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(backgroundColor, shape = CircleShape),
                )
            },
            title = TextHolder.Value(emailRelay.name),
            selected = selected,
            onClick = onClick,
        )
    }

    fun createTypeAction(
        type: GeneratorType2,
        selected: Boolean,
        onClick: () -> Unit,
    ): FlatItemAction {
        val primaryIcon = when {
            type is GeneratorType2.PinCode -> Icons.Outlined.Numbers
            type.password -> Icons.Outlined.Password
            type.sshKey -> Icons.Outlined.Terminal
            type.gpgKey -> Icons.Outlined.KeyguardGpgKey
            type is GeneratorType2.Username -> Icons.Outlined.AlternateEmail
            else -> Icons.Outlined.Mail
        }
        val secondaryIcon = when {
            type.sshKey -> Icons.Outlined.Key
            else -> null
        }
        return FlatItemAction(
            id = "generator.type.${type.key}",
            title = type.title,
            leading = iconSmall(primaryIcon, secondaryIcon),
            selected = selected,
            onClick = onClick,
        )
    }

    return combine(
        typesAllFlow,
        typeFlow,
    ) { allTypes, type ->
        val shouldShowEmailRelayProTip = allTypes.none { it is GeneratorType2.EmailRelay }

        val typeTitle = translate(type.title)
        val typeItems = buildContextItems {
            var prevGroup: String? = null
            allTypes.forEachIndexed { index, item ->
                if (index > 0) {
                    val groupChanged = prevGroup != item.group
                    if (groupChanged) {
                        if (
                            prevGroup == GENERATOR_TYPE_GROUP_USERNAME &&
                            shouldShowEmailRelayProTip
                        ) {
                            val tipBody = translate(Res.string.pro_tip_generate_email_relay_title)
                            val tip = translate(Res.string.pro_tip, tipBody)
                            this += ContextItem.Custom {
                                FlatItemLayout(
                                    content = {
                                        Text(
                                            text = tip,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    },
                                    trailing = {
                                        ChevronIcon()
                                    },
                                    onClick = {
                                        val route = EmailRelayListRoute
                                        val intent = NavigationIntent.NavigateToRoute(route)
                                        navigate(intent)
                                    },
                                )
                            }
                        }

                        this += ContextItem.Section()
                    }
                }

                val selected = item.key == type.key
                val onClick: () -> Unit = {
                    typeSink.value = item.key
                }
                when (item) {
                    is GeneratorType2.EmailRelay -> {
                        this += createEmailRelayAction(
                            emailRelay = item.config,
                            selected = selected,
                            onClick = onClick,
                        )
                    }

                    else -> {
                        this += createTypeAction(
                            type = item,
                            selected = selected,
                            onClick = onClick,
                        )
                    }
                }

                prevGroup = item.group
            }
        }
        GeneratorState.Type(
            title = typeTitle,
            showPicker = allTypes.size > 1,
            items = typeItems,
        )
    }
}

private data class ValueGenerationEvent(
    val id: String,
    val data: Loadable<Data>,
) {
    data class Data(
        val result: Either<Throwable, GetPasswordResult?>,
        val type: GeneratorType2,
    )
}

private suspend fun getWebUriContextWords(
    tldService: TldService,
    uris: List<String>,
): List<String> {
    return uris
        .flatMap { uri ->
            val isValidUri = validateUri(uri) == ValidationUri.OK
            if (!isValidUri) {
                return@flatMap emptyList()
            }

            val host = runCatching {
                // We want to only take the web HTTP(s) URIs and
                // ignore everything else.
                val finalUri = when {
                    uri.startsWith("http://", ignoreCase = true) ||
                            uri.startsWith("https://", ignoreCase = true) -> uri

                    !uri.contains("://") -> "http://$uri"
                    else -> null
                } ?: return@runCatching null
                val parsedUri = URLBuilder(finalUri).build()
                parsedUri.host
            }.getOrNull()
                ?: return@flatMap emptyList()

            val domain = tldService.getDomainName(host)
                .attempt()
                .bind()
                .getOrNull()
            listOfNotNull(domain, host)
        }
        .distinct()
        .sorted()
}
