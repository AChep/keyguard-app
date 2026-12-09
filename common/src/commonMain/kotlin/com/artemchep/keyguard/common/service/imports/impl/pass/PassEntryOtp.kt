package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.imports.mapping.ImportedTotp
import com.artemchep.keyguard.common.service.imports.mapping.importedTotp
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter

/** The scheme of an otpauth URI, and the key of a line that holds one. */
private const val OTP_AUTH_KEY = "otpauth"
private const val URI_SCHEME_SEPARATOR = "://"
private const val OTP_AUTH_PREFIX = OTP_AUTH_KEY + URI_SCHEME_SEPARATOR

private const val STEAM_PREFIX = "steam://"
private const val STEAM_REPRESENTATION = "steamguard"
private const val STEAM_DIGITS = "s"

/** The keys whose value is a one-time password. */
internal val PASS_OTP_KEYS = setOf(OTP_AUTH_KEY, "otp", "totp")

private const val IOS_SECRET = "otp_secret"
private const val IOS_TYPE = "otp_type"
private const val IOS_REPRESENTATION = "otp_representation"
private val IOS_TYPES = setOf("totp", "hotp")

/** The other `otp_*` fields of Pass for iOS, each with the otpauth parameter it becomes. */
private val IOS_PARAMETERS = mapOf(
    "otp_algorithm" to "algorithm",
    "otp_period" to "period",
    "otp_digits" to "digits",
    "otp_counter" to "counter",
)

/**
 * Where a one-time password was found. When several are usable, the earliest
 * source wins, then the earliest line.
 */
private enum class PassOtpSource {
    /** A line that is an otpauth URI. */
    UriLine,

    /** A one-time password key whose value is a URI. */
    KeyUri,

    /** A one-time password key whose value is a bare secret. */
    KeySecret,

    /** The `otp_*` fields of Pass for iOS. */
    PassForIos,
}

private class PassOtpCandidate(
    val source: PassOtpSource,
    /** The lines the one-time password is read from. */
    val indices: List<Int>,
    val totp: ImportedTotp,
)

internal class PassEntryOtp(
    val totp: String?,
    /** The values Keyguard cannot generate codes from. */
    val invalidCount: Int,
)

/** Whether the [line] is an otpauth URI, as pass-otp writes one. */
internal fun isOtpAuthLine(
    line: String,
): Boolean = line.trimStart().startsWith(OTP_AUTH_PREFIX, ignoreCase = true)

/**
 * Takes the first usable one-time password. Every value Keyguard cannot
 * generate codes from is counted, and its lines stay in the notes.
 */
internal fun PassEntryLines.takeOtp(): PassEntryOtp {
    val candidates = otpLineCandidates() + listOfNotNull(passForIosCandidate())
    val winner = candidates
        .sortedBy { it.source }
        .firstOrNull { it.totp is ImportedTotp.Valid }
    winner?.indices?.forEach(::consume)
    return PassEntryOtp(
        totp = (winner?.totp as? ImportedTotp.Valid)?.raw,
        invalidCount = candidates.count { it.totp is ImportedTotp.Invalid },
    )
}

private fun PassEntryLines.otpLineCandidates(): List<PassOtpCandidate> = free().mapNotNull { index ->
    val line = lines[index]
    val pair = pairs[index]
    when {
        isOtpAuthLine(line) -> PassOtpCandidate(
            source = PassOtpSource.UriLine,
            indices = listOf(index),
            totp = importedPassTotp(line.trim()),
        )

        pair == null || pair.key !in PASS_OTP_KEYS || pair.value.isEmpty() -> null
        else -> otpKeyCandidate(index, pair)
    }
}

/**
 * An `otpauth` value must be an otpauth URI; one written with its scheme
 * split off as the key, `otpauth: //totp/…`, gets it back. An `otp` or
 * `totp` value may also be a bare secret.
 */
private fun otpKeyCandidate(
    index: Int,
    pair: PassKeyValue,
): PassOtpCandidate {
    val isOtpAuthKey = pair.key == OTP_AUTH_KEY
    val value = if (isOtpAuthKey && pair.value.startsWith("//")) {
        "$OTP_AUTH_KEY:${pair.value}"
    } else {
        pair.value
    }
    val totp = if (isOtpAuthKey && !isOtpAuthLine(value)) {
        ImportedTotp.Invalid
    } else {
        importedPassTotp(value)
    }
    return PassOtpCandidate(
        source = if (URI_SCHEME_SEPARATOR in value) PassOtpSource.KeyUri else PassOtpSource.KeySecret,
        indices = listOf(index),
        totp = totp,
    )
}

/**
 * Reads a one-time password. An otpauth URI that marks a Steam Guard code
 * with `representation=steamguard` or `digits=s` becomes the `steam://` URI
 * Keyguard reads; `encoder=steam` needs nothing, Keyguard reads it as is.
 */
private fun importedPassTotp(
    raw: String,
): ImportedTotp = importedTotp(steamUriOrNull(raw) ?: raw)

private fun steamUriOrNull(
    uri: String,
): String? {
    val parameters = uri
        .takeIf(::isOtpAuthLine)
        ?.let { runCatchingNonFatal { Url(it).parameters }.getOrNull() }
        ?: return null
    val isSteam = parameters["representation"].equals(STEAM_REPRESENTATION, ignoreCase = true) ||
        parameters["digits"].equals(STEAM_DIGITS, ignoreCase = true)
    return parameters["secret"]
        ?.takeIf { isSteam && it.isNotBlank() }
        ?.let { STEAM_PREFIX + it }
}

/**
 * Pass for iOS once kept a one-time password as `otp_*` fields. They build an
 * otpauth URI, or a `steam://` one for `otp_representation: steamguard`, and
 * every one of them is taken along with the secret.
 */
private fun PassEntryLines.passForIosCandidate(): PassOtpCandidate? {
    val fields = (listOf(IOS_SECRET, IOS_TYPE, IOS_REPRESENTATION) + IOS_PARAMETERS.keys)
        .mapNotNull { key -> find(setOf(key))?.let { index -> key to index } }
        .toMap()
    val values = fields
        .mapNotNull { (key, index) -> pairs[index]?.let { pair -> key to pair.value } }
        .toMap()
    val secret = values[IOS_SECRET]
        ?: return null
    val type = values[IOS_TYPE]
        ?.lowercase()
        ?.takeIf { it in IOS_TYPES }
    val raw = when {
        values[IOS_REPRESENTATION].equals(STEAM_REPRESENTATION, ignoreCase = true) -> STEAM_PREFIX + secret
        type != null -> passForIosOtpAuthUri(type, secret, values)
        else -> null
    }
    return PassOtpCandidate(
        source = PassOtpSource.PassForIos,
        indices = fields.values.toList(),
        totp = raw?.let(::importedTotp) ?: ImportedTotp.Invalid,
    )
}

private fun passForIosOtpAuthUri(
    type: String,
    secret: String,
    values: Map<String, String>,
): String = buildString {
    append(OTP_AUTH_PREFIX)
    append(type)
    append("/?secret=")
    append(secret.encodeURLParameter())
    IOS_PARAMETERS.forEach { (key, parameter) ->
        val parameterValue = values[key]
            ?: return@forEach
        append('&')
        append(parameter)
        append('=')
        append(parameterValue.encodeURLParameter())
    }
}
