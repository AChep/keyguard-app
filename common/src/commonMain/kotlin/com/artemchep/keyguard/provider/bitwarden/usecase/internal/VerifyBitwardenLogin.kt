package com.artemchep.keyguard.provider.bitwarden.usecase.internal

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.getProfile
import com.artemchep.keyguard.provider.bitwarden.codec.decode
import com.artemchep.keyguard.provider.bitwarden.crypto.accountCrypto
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.requireTrustedProfileId
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.requireTrustedProfileSecurityStamp
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.requireTrustedProfileSecurityVersion
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_changed_retry
import com.artemchep.keyguard.res.account_sign_in_error_no_verified_profile

internal class SignInConflictException :
    IllegalStateException(),
    Readable {
    override val title get() = TextHolder.Res(Res.string.account_changed_retry)
}

internal class MissingTrustedProfileException :
    IllegalStateException(),
    Readable {
    override val title get() = TextHolder.Res(Res.string.account_sign_in_error_no_verified_profile)
}

/** Password and SSO replacements must both prove ownership before touching the saved token. */
class VerifyBitwardenLogin(
    private val httpClientProvider: BitwardenHttpClientProvider,
    private val cipherEncryptor: CipherEncryptor,
    private val base64Service: Base64Service,
) {
    internal suspend operator fun invoke(
        previous: BitwardenToken,
        candidate: BitwardenToken,
    ): VerifiedLogin {
        require(candidate.id == previous.id)
        if (candidate.env.mutualTls != previous.env.mutualTls) throw SignInConflictException()
        require(candidate.env == previous.env)
        require(previous.user.email.equals(candidate.user.email.trim(), ignoreCase = true))
        val env = candidate.env.back()
        val profile = env.api.accounts.getProfile(
            httpClient = httpClientProvider.client(env),
            env = env,
            token = requireNotNull(candidate.token).accessToken,
        )
        require(profile.email.equals(previous.user.email.trim(), ignoreCase = true))
        requireTrustedProfileId(previous.sso?.userId, profile.id)
        requireTrustedProfileId(candidate.sso?.userId, profile.id)
        val crypto = candidate.accountCrypto(profile, cipherEncryptor, base64Service)
        return VerifiedLogin(
            profile = BitwardenProfile.decode(
                accountId = candidate.id,
                entity = profile,
                unofficialServer = false,
                keyring = crypto.keyring,
                base64Service = base64Service,
            ),
            freshSession = candidate.token.accessToken != previous.token?.accessToken,
        )
    }
}

internal class VerifiedLogin(
    private val profile: BitwardenProfile,
    private val freshSession: Boolean,
) {
    /** Recheck the latest trust state in the same transaction as the replacement. */
    fun requireMatches(
        account: BitwardenToken,
        stored: BitwardenProfile?,
    ): BitwardenProfile {
        check(profile.accountId == account.id)
        val trustedId = stored?.profileId ?: account.sso?.userId
        if (trustedId.isNullOrBlank()) throw MissingTrustedProfileException()
        requireTrustedProfileId(trustedId, profile.profileId)
        // An SSO subject may be known before the first full sync.
        if (stored == null) return profile
        requireTrustedProfileSecurityVersion(stored.securityVersion, profile.securityVersion)
        // A password change can revoke sessions without rotating the vault key.
        // Only explicit reauthentication may accept that transition.
        val canRotate = freshSession && stored.securityStamp.isNotBlank() &&
            profile.securityStamp.isNotBlank() && profile.keyBase64.isNotBlank() &&
            stored.keyBase64 == profile.keyBase64
        if (!canRotate) requireTrustedProfileSecurityStamp(stored.securityStamp, profile.securityStamp)
        return stored.copy(securityStamp = profile.securityStamp, securityVersion = profile.securityVersion)
    }
}
