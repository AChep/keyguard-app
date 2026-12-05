package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.CipherExpiringCheck
import com.artemchep.keyguard.common.util.toIsoLocalDateOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus

/**
 * @author Artem Chepurnyi
 */
class CipherExpiringCheckImpl : CipherExpiringCheck {
    private val timeZone get() = TimeZone.currentSystemDefault()

    override fun invoke(secret: DSecret, now: Instant): Instant? {
        val soon = now
            .plus(3, DateTimeUnit.MONTH, timeZone)
        return when (secret.type) {
            DSecret.Type.Login -> null
            DSecret.Type.Card -> expiringCard(secret, soon)
            DSecret.Type.Identity -> null
            DSecret.Type.SecureNote -> null
            DSecret.Type.SshKey -> null
            DSecret.Type.BankAccount -> null
            DSecret.Type.DriversLicense -> expiringIsoDate(secret.driversLicense?.expirationDate, soon)
            DSecret.Type.Passport -> expiringIsoDate(secret.passport?.expirationDate, soon)
            DSecret.Type.GpgKey -> null
            DSecret.Type.Environment -> null
            DSecret.Type.None -> null
        }
    }

    private fun expiringCard(secret: DSecret, now: Instant): Instant? {
        val cardDate = kotlin.runCatching {
            val card = secret.card ?: return null
            val month = card.expMonth
                ?.trim()
                ?.toIntOrNull()
            val year = card.expYear
                ?.trim()
                ?.toIntOrNull()
            // If the year is unknown then there's no way
            // we know when the card is expiring.
                ?: return null
            val finalYear = if (year <= 99) 2000 + year else year
            LocalDate(finalYear, month ?: 1, 1)
        }.getOrNull()
        // Card might have invalid month and year, and it's perfectly
        // fine for the check. So we just ignore the crash and report that
        // the card is not expiring.
            ?: return null
        val cardInstant = cardDate
            // The card expiry date is inclusive, so the actual time
            // is the first day of the next month.
            .plus(1, DateTimeUnit.MONTH)
            .atStartOfDayIn(timeZone)
        return cardInstant.takeIf { it <= now }
    }

    /**
     * The end of the [expirationDate] of a document, such as a driver's
     * license or a passport, or `null` if that is after [now].
     */
    private fun expiringIsoDate(expirationDate: String?, now: Instant): Instant? {
        // Bitwarden writes the date as YYYY-MM-DD; a document with a date in
        // any other format is reported as not expiring.
        val date = expirationDate
            ?.toIsoLocalDateOrNull()
            ?: return null
        val expirationInstant = date
            // The expiration date is inclusive, so the document expires
            // at the end of that day; the banner then shows that date.
            .plus(1, DateTimeUnit.DAY)
            .atStartOfDayIn(timeZone)
            .minus(1.milliseconds)
        return expirationInstant.takeIf { it <= now }
    }
}
