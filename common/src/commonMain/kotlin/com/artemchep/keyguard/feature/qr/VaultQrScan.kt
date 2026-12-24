package com.artemchep.keyguard.feature.qr

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.parseOtpAuthLabel
import com.artemchep.keyguard.common.service.googleauthenticator.util.OtpMigrationConst
import com.artemchep.keyguard.common.service.imports.mapping.canonicalSecretOrNull
import com.artemchep.keyguard.feature.p2psync.model.PairingCode
import com.artemchep.keyguard.feature.p2psync.model.PairingCodeDecoding
import com.artemchep.keyguard.feature.p2psync.model.SyncScope
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.util.fidohybrid.HybridQr
import io.ktor.http.Url
import kotlin.time.Clock

enum class VaultQrAction(val cameraOnly: Boolean = false) {
    PASSKEY(cameraOnly = true),
    BROWSER(cameraOnly = true),
    WEB(cameraOnly = true),
    PAIR,
    AUTHENTICATOR,
    MIGRATION,
    UNSUPPORTED,
}

/** The same set drives both the guide and acceptance of live and imported codes. */
class VaultQrCapabilities(
    webSharing: Boolean,
    passkeys: Boolean,
) {
    val actions = VaultQrAction.entries.filter {
        when (it) {
            VaultQrAction.WEB -> webSharing
            VaultQrAction.PASSKEY -> passkeys
            VaultQrAction.UNSUPPORTED -> false
            else -> true
        }
    }

    fun accepts(
        action: VaultQrAction,
        live: Boolean,
    ) = action in actions && (live || !action.cameraOnly)
}

/**
 * A single-use handoff between the vault camera and an existing feature. Never put the
 * payload in a route descriptor, a saved field, a deep link or an error. The destination
 * parses it again at use time (in particular after a password prompt or a relay choice).
 */
class VaultQrScan private constructor(
    val action: VaultQrAction,
    private var payload: String?,
) {
    val pending get() = payload != null

    fun take(): String? = payload.also { payload = null }

    override fun toString() = "VaultQrScan($action)"

    companion object {
        // Larger than a single QR's maximum byte capacity. Bound image and bridge inputs too.
        private const val MAX_LENGTH = 4096

        fun read(
            text: String,
            live: Boolean,
            capabilities: VaultQrCapabilities,
            now: Long = Clock.System.now().toEpochMilliseconds(),
        ): VaultQrScan {
            val action = runCatchingNonFatal {
                require(text.length in 1..MAX_LENGTH && text.none { it.isISOControl() })
                classify(text, now).also { require(capabilities.accepts(it, live)) }
            }.getOrDefault(VaultQrAction.UNSUPPORTED)
            return VaultQrScan(action, text.takeUnless { action == VaultQrAction.UNSUPPORTED })
        }

        private fun classify(
            text: String,
            now: Long,
        ): VaultQrAction = when {
            text.startsWith("FIDO:/") -> {
                HybridQr.parse(text).clear()
                VaultQrAction.PASSKEY
            }

            text.startsWith("KGS1:") -> {
                val profile = if (text.startsWith("KGS1:W1:")) ShareProfile.Web else ShareProfile.Fill
                ShareInvite.parse(text, now, profile).secret.fill(0)
                if (profile == ShareProfile.Web) VaultQrAction.WEB else VaultQrAction.BROWSER
            }

            text.startsWith(PairingCode.PREFIX, ignoreCase = true) -> {
                val code = PairingCode.decode(text, SyncScope.APP)
                require(code is PairingCodeDecoding.Valid)
                code.code.psk.fill(0)
                require(!code.code.isExpired(now))
                VaultQrAction.PAIR
            }

            text.startsWith(OtpMigrationConst.PREFIX + "offline?", ignoreCase = true) -> {
                // The import service validates the protobuf and the entries before offering them.
                val data = Url(text).parameters.getAll("data")?.singleOrNull()
                require(!data.isNullOrBlank())
                VaultQrAction.MIGRATION
            }

            else -> {
                scannedKey(text)
                VaultQrAction.AUTHENTICATOR
            }
        }
    }
}

internal class ScannedKey(
    val issuer: String?,
    val username: String?,
    val uri: String,
)

/** The editor accepts bare secrets and defaults unknown otpauth types to TOTP. A vault scan must not. */
internal fun scannedKey(text: String): ScannedKey {
    val otp = text.startsWith("otpauth://totp/", true) || text.startsWith("otpauth://hotp/", true)
    require(otp || text.startsWith("steam://", true) || text.startsWith("motp://", true))
    val token = requireNotNull(TotpToken.parse(text).getOrNull())
    if (token is TotpToken.MobileAuth) {
        require(token.secret.isNotBlank())
        return ScannedKey(token.issuer, token.username, text)
    }
    val secret = requireNotNull(token.canonicalSecretOrNull())
    require(secret.length % BASE32_BLOCK_CHARS in validBase32Remainders)
    return if (otp) scannedOtpKey(text, token) else ScannedKey(null, null, text)
}

private fun scannedOtpKey(
    text: String,
    token: TotpToken,
): ScannedKey {
    val url = Url(text)
    val params = url.parameters
    require(params.names().all { params.getAll(it)?.size == 1 })
    require(params["algorithm"]?.lowercase() in algorithms)
    require(params["encoder"] == null || token is TotpToken.SteamAuth)
    params["period"]?.let { require(it.toLong() in 1..Int.MAX_VALUE.toLong()) }
    if (token is TotpToken.HotpAuth) require(requireNotNull(params["counter"]).toLong() >= 0L)
    val label = parseOtpAuthLabel(url)
    val issuer = params["issuer"]?.trim()?.takeIf { it.isNotEmpty() } ?: label.issuer
    return ScannedKey(issuer, label.username, text)
}

// A final unpadded Base32 block encodes 0, 1, 2, 3 or 4 whole bytes.
private const val BASE32_BLOCK_CHARS = 8
private val validBase32Remainders = setOf(0, 2, 4, 5, 7)
private val algorithms = setOf(null, "sha1", "sha256", "sha512")
