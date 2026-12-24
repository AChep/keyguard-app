package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.DSecret
import kotlin.time.Instant

interface CipherExpiringCheck : (DSecret, Instant) -> Instant?

/** The stored card expiry year or document expiry date. */
internal val DSecret.expirationField: String?
    get() = when (type) {
        DSecret.Type.Card -> card?.expYear
        DSecret.Type.DriversLicense -> driversLicense?.expirationDate
        DSecret.Type.Passport -> passport?.expirationDate
        DSecret.Type.Login,
        DSecret.Type.Identity,
        DSecret.Type.SecureNote,
        DSecret.Type.SshKey,
        DSecret.Type.BankAccount,
        DSecret.Type.GpgKey,
        DSecret.Type.Environment,
        DSecret.Type.None,
        -> null
    }
