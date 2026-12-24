package com.artemchep.keyguard.common.model

import arrow.core.Either
import arrow.core.Either.Companion.catch
import arrow.core.flatten
import arrow.core.right
import com.artemchep.keyguard.common.exception.OtpEmptySecretKeyException
import io.ktor.http.Url

private const val PREFIX_OTP_AUTH = "otpauth://"
private const val PREFIX_OTP_STEAM = "steam://"
private const val PREFIX_OTP_MOBILE = "motp://"

private val otpDigitsRange = 1..9

sealed interface TotpToken {
    companion object {
        fun parse(
            url: String,
        ): Either<Throwable, TotpToken> = catch {
            when {
                url.startsWith(PREFIX_OTP_AUTH, ignoreCase = true) -> parseOtpAuth(url)
                url.startsWith(PREFIX_OTP_STEAM, ignoreCase = true) -> parseOtpSteam(url)
                url.startsWith(PREFIX_OTP_MOBILE, ignoreCase = true) -> parseOtpMobile(url)
                else -> {
                    // By default we think that the url is a key and the token
                    // type is otp-auth.
                    TotpAuth.Builder()
                        .build(
                            keyBase32 = url,
                            raw = url,
                        )
                        .right()
                }
            }
        }.flatten()
    }

    val raw: String
    val digits: Int

    data class TotpAuth(
        val algorithm: CryptoHashAlgorithm,
        val keyBase32: String,
        override val raw: String,
        override val digits: Int,
        val period: Long,
        val username: String? = null,
        val issuer: String? = null,
    ) : TotpToken {
        internal class Builder(
            var algorithm: CryptoHashAlgorithm = CryptoHashAlgorithm.SHA_1,
            var digits: Int = 6,
            var period: Long = 30L,
            var username: String? = null,
            var issuer: String? = null,
        ) {
            fun build(
                raw: String,
                keyBase32: String,
            ) = TotpAuth(
                algorithm = algorithm,
                digits = digits,
                period = period,
                keyBase32 = keyBase32,
                raw = raw,
                username = username,
                issuer = issuer,
            )
        }
    }

    data class HotpAuth(
        val algorithm: CryptoHashAlgorithm,
        val keyBase32: String,
        override val raw: String,
        override val digits: Int,
        val counter: Long,
    ) : TotpToken {
        internal class Builder(
            var algorithm: CryptoHashAlgorithm = CryptoHashAlgorithm.SHA_1,
            var digits: Int = 6,
            var counter: Long = 0L,
        ) {
            fun build(
                raw: String,
                keyBase32: String,
            ) = HotpAuth(
                algorithm = algorithm,
                digits = digits,
                counter = counter,
                keyBase32 = keyBase32,
                raw = raw,
            )
        }
    }

    data class SteamAuth(
        val algorithm: CryptoHashAlgorithm,
        val keyBase32: String,
        override val raw: String,
    ) : TotpToken {
        companion object {
            const val PERIOD = 30L
            const val DIGITS = 5
        }

        override val digits: Int get() = DIGITS

        val period: Long get() = PERIOD
    }

    data class MobileAuth(
        val issuer: String?,
        val username: String?,
        val secret: String,
        val pin: String?,
        override val raw: String,
    ) : TotpToken {
        companion object {
            // The mOTP code is derived from the current epoch-time 
            // in a 10 second granularity. In is valid for the next 3 minutes.
            //
            // See: https://motp.sourceforge.net/#1.1
            const val PERIOD = 10L
            const val DIGITS = 6
        }

        override val digits: Int get() = DIGITS

        val period: Long get() = PERIOD
    }
}

private fun parseOtpAuth(
    url: String,
): Either<Throwable, TotpToken> = Either.catch {
    val parsedUrl = Url(url)
    when {
        parsedUrl.host == "hotp" -> parseHotpAuth(url, parsedUrl)
        parsedUrl.host == "totp" && parsedUrl.parameters["encoder"].equals("steam", ignoreCase = true) ->
            parseSteamOtpAuth(url, parsedUrl)
        // totp
        else -> parseTotpAuth(url, parsedUrl)
    }
}.flatten()

/** KeePassXC represents Steam OTPs using an explicit otpauth encoder. */
private fun parseSteamOtpAuth(
    raw: String,
    url: Url,
): Either<Throwable, TotpToken.SteamAuth> = Either.catch {
    val params = url.parameters
    // SteamAuth has fixed digits and period; do not silently discard settings
    // that would generate different codes in the source application.
    params["digits"]?.also {
        require(parseOtpDigits(it) == TotpToken.SteamAuth.DIGITS) {
            "Steam OTP digits must be ${TotpToken.SteamAuth.DIGITS}."
        }
    }
    params["period"]?.also {
        require(it.toLongOrNull() == TotpToken.SteamAuth.PERIOD) {
            "Steam OTP period must be ${TotpToken.SteamAuth.PERIOD}."
        }
    }
    val keyBase32 = params["secret"].orEmpty()
    if (keyBase32.isBlank()) {
        throw OtpEmptySecretKeyException()
    }
    val algorithm = params["algorithm"]?.let(::parseHashAlgorithmOrNull)
        ?: CryptoHashAlgorithm.SHA_1
    TotpToken.SteamAuth(
        algorithm = algorithm,
        keyBase32 = keyBase32,
        raw = raw,
    )
}

private fun parseTotpAuth(
    raw: String,
    url: Url,
): Either<Throwable, TotpToken> = Either.catch {
    val builder = TotpToken.TotpAuth.Builder()
    var keyBase32 = ""

    // Parse the parameters of the otp auth
    val params = url.parameters
    params["digits"]?.also { digitsParam ->
        builder.digits = parseOtpDigits(digitsParam)
    }
    params["period"]?.also { periodParam ->
        val n = periodParam.toLongOrNull()
            ?: return@also
        if (n > 0L) {
            builder.period = n
        }
    }
    params["secret"]?.also { secretParam ->
        keyBase32 = secretParam
    }
    params["algorithm"]?.also { algorithmParam ->
        val alg = parseHashAlgorithmOrNull(algorithmParam)
            ?: return@also
        builder.algorithm = alg
    }

    val label = parseOtpAuthLabel(url)
    builder.username = label.username
    // The Key Uri Format allows the issuer both as a query parameter and as the
    // label prefix; the parameter is the authoritative one.
    builder.issuer = params["issuer"]?.trim()?.takeIf { it.isNotEmpty() }
        ?: label.issuer

    if (keyBase32.isBlank()) {
        throw OtpEmptySecretKeyException()
    }

    builder.build(
        keyBase32 = keyBase32,
        raw = raw,
    )
}

internal data class OtpAuthLabel(
    val issuer: String?,
    val username: String?,
)

/**
 * Extracts the label of an otpauth URI — its decoded path, e.g. `ACME Co:alice`
 * for `otpauth://totp/ACME%20Co:alice?...` — and splits it on the first `:` into
 * the optional issuer prefix and the account name.
 */
internal fun parseOtpAuthLabel(
    url: Url,
): OtpAuthLabel {
    val label = url.segments.joinToString(separator = "/")
    val colonIndex = label.indexOf(':')
    if (colonIndex < 0) {
        return OtpAuthLabel(
            issuer = null,
            username = label.trim().takeIf { it.isNotEmpty() },
        )
    }
    return OtpAuthLabel(
        issuer = label.substring(0, colonIndex).trim().takeIf { it.isNotEmpty() },
        username = label.substring(colonIndex + 1).trim().takeIf { it.isNotEmpty() },
    )
}

private fun parseHotpAuth(
    raw: String,
    url: Url,
): Either<Throwable, TotpToken> = Either.catch {
    val builder = TotpToken.HotpAuth.Builder()
    var keyBase32 = ""

    // Parse the parameters of the otp auth
    val params = url.parameters
    params["digits"]?.also { digitsParam ->
        builder.digits = parseOtpDigits(digitsParam)
    }
    params["counter"]?.also { counterParam ->
        val n = counterParam.toLongOrNull()
            ?: return@also
        builder.counter = n
    }
    params["secret"]?.also { secretParam ->
        keyBase32 = secretParam
    }
    params["algorithm"]?.also { algorithmParam ->
        val alg = parseHashAlgorithmOrNull(algorithmParam)
            ?: return@also
        builder.algorithm = alg
    }

    if (keyBase32.isBlank()) {
        throw OtpEmptySecretKeyException()
    }

    builder.build(
        keyBase32 = keyBase32,
        raw = raw,
    )
}

private fun parseHashAlgorithmOrNull(name: String) = when (name.lowercase()) {
    "sha1" -> CryptoHashAlgorithm.SHA_1
    "sha256" -> CryptoHashAlgorithm.SHA_256
    "sha512" -> CryptoHashAlgorithm.SHA_512
    "md5" -> throw IllegalArgumentException("MD5 is not supported for HOTP/TOTP.")
    else -> null
}

private fun parseOtpDigits(
    value: String,
): Int {
    val digits = value.toIntOrNull()
        ?: throw IllegalArgumentException("OTP digits must be a number.")
    require(digits in otpDigitsRange) {
        "OTP digits must be between ${otpDigitsRange.first} and ${otpDigitsRange.last}."
    }
    return digits
}

private fun parseOtpSteam(
    url: String,
): Either<Throwable, TotpToken.SteamAuth> = Either.catch {
    val keyBase32 = url.substring(PREFIX_OTP_STEAM.length)
    TotpToken.SteamAuth(
        algorithm = CryptoHashAlgorithm.SHA_1,
        keyBase32 = keyBase32,
        raw = url,
    )
}

// See:
// https://motp.sourceforge.net/#1.1
//
// Example of the modified mOTP URI:
// motp://Google:artemchep?secret=haha&pin=1234
private fun parseOtpMobile(
    url: String,
): Either<Throwable, TotpToken.MobileAuth> = Either.catch {
    val data = url.substring(PREFIX_OTP_MOBILE.length)
    val (issuer, username, params) = kotlin.run {
        val parts = data.split('?')
        if (parts.size != 2) {
            throw IllegalArgumentException("URI is not a valid mOTP")
        }

        val host = parts[0].split(':')
        // First part is the issuer, second part of the host is the
        // username. Both of these can be empty.
        val issuer = host[0]
            .takeIf { it.isNotEmpty() }
        val username = host.getOrNull(1)
            ?.takeIf { it.isNotEmpty() }

        val params = kotlin.run {
            val fakeUrlString = "https://google.com?" + parts[1]
            val fakeUrl = Url(fakeUrlString)
            fakeUrl.parameters
        }
        Triple(
            issuer,
            username,
            params,
        )
    }

    val secret = params["secret"]
    if (secret.isNullOrBlank()) {
        throw OtpEmptySecretKeyException()
    }
    val pin = params["pin"]
    TotpToken.MobileAuth(
        issuer = issuer,
        username = username,
        secret = secret,
        pin = pin,
        raw = url,
    )
}
