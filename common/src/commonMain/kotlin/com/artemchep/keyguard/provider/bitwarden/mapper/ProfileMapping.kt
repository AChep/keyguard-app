package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.util.RGBToHSL
import com.artemchep.keyguard.common.util.toColorInt
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.common.model.generateAccentColors

fun BitwardenProfile.toDomain(
    accountHost: String,
): DProfile {
    val accentColor = run {
        val avatarColor = runCatching {
            avatarColor
                ?.toColorInt()
                ?.let(::ArgbColor)
                ?.let { color ->
                    val hsl = FloatArray(3)
                    RGBToHSL(
                        rf = color.red,
                        gf = color.green,
                        bf = color.blue,
                        outHsl = hsl,
                    )
                    generateAccentColors(
                        hue = hsl[0],
                    )
                }
        }.getOrNull()
        avatarColor
            ?: run {
                val colors = generateAccentColors(profileId)
                colors
            }
    }
    return DProfile(
        accountId = accountId,
        profileId = profileId,
        email = email,
        emailVerified = emailVerified,
        keyBase64 = keyBase64,
        privateKeyBase64 = privateKeyBase64,
        accentColor = accentColor,
        accountHost = accountHost,
        accountIcons = accountIcons,
        name = name,
        description = description.orEmpty(),
        premium = premium,
        premiumFromOrganization = premiumFromOrganization,
        creationDate = creationDate,
        hidden = hidden,
        securityStamp = securityStamp,
        twoFactorEnabled = twoFactorEnabled,
        masterPasswordHint = masterPasswordHint,
        masterPasswordHintEnabled = masterPasswordHintEnabled,
        unofficialServer = unofficialServer,
        serverVersion = serverVersion,
    )
}
