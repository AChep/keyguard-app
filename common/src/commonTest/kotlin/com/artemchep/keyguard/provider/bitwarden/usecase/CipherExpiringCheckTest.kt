package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

class CipherExpiringCheckTest {
    private val check = CipherExpiringCheckImpl()

    private val timeZone = TimeZone.currentSystemDefault()

    /** Noon, so that the time zone of the machine never moves the date. */
    private val now = LocalDate(2026, 11, 15)
        .atStartOfDayIn(timeZone)
        .plus(12.hours)

    @Test
    fun `a license that expires within 3 months is expiring at the end of its date`() {
        val expiring = check(license("2027-01-20"), now)

        assertEquals(endOf(LocalDate(2027, 1, 20)), expiring)
        // The banner formats this instant: it must show the license's own date.
        assertEquals(LocalDate(2027, 1, 20), expiring?.toLocalDateTime(timeZone)?.date)
    }

    @Test
    fun `a license that expired is expiring`() {
        val expiring = check(license("2025-03-01"), now)

        assertEquals(endOf(LocalDate(2025, 3, 1)), expiring)
    }

    @Test
    fun `a license is still valid on its expiration date`() {
        val expiring = check(license(" 2026-11-15 "), now)

        assertEquals(endOf(LocalDate(2026, 11, 15)), expiring)
        assertTrue(expiring!! > now)
    }

    /** The last moment of [date] in the system time zone. */
    private fun endOf(date: LocalDate) = date
        .plus(1, DateTimeUnit.DAY)
        .atStartOfDayIn(timeZone)
        .minus(1.milliseconds)

    @Test
    fun `a license that expires in more than 3 months is not expiring`() {
        assertNull(check(license("2027-05-01"), now))
    }

    @Test
    fun `a license with a date in another format is not expiring`() {
        assertNull(check(license("01/20/2027"), now))
        assertNull(check(license("2027-01"), now))
    }

    @Test
    fun `a license without a date is not expiring`() {
        assertNull(check(license(""), now))
        assertNull(check(license("  "), now))
        assertNull(check(license(null), now))
        val noLicense = createSecret(
            id = "license",
            type = DSecret.Type.DriversLicense,
        )
        assertNull(check(noLicense, now))
    }

    @Test
    fun `a passport that expires within 3 months is expiring at the end of its date`() {
        val expiring = check(passport("2027-01-20"), now)

        assertEquals(endOf(LocalDate(2027, 1, 20)), expiring)
        assertEquals(LocalDate(2027, 1, 20), expiring?.toLocalDateTime(timeZone)?.date)
    }

    @Test
    fun `a passport that expired is expiring`() {
        assertEquals(endOf(LocalDate(2025, 3, 1)), check(passport("2025-03-01"), now))
    }

    @Test
    fun `a passport is still valid on its expiration date`() {
        val expiring = check(passport(" 2026-11-15 "), now)

        assertEquals(endOf(LocalDate(2026, 11, 15)), expiring)
        assertTrue(expiring!! > now)
    }

    @Test
    fun `a passport that expires in more than 3 months is not expiring`() {
        assertNull(check(passport("2032-06-07"), now))
    }

    @Test
    fun `a passport with a date in another format is not expiring`() {
        assertNull(check(passport("20/01/2027"), now))
    }

    @Test
    fun `a passport without a date is not expiring`() {
        assertNull(check(passport(""), now))
        assertNull(check(passport(null), now))
        val noPassport = createSecret(
            id = "passport",
            type = DSecret.Type.Passport,
        )
        assertNull(check(noPassport, now))
    }

    @Test
    fun `the expiration date of a passport is read only from a passport item`() {
        // A license item never reads a passport, and the other way around.
        val license = license(null).copy(
            passport = DSecret.Passport(expirationDate = "2026-12-01"),
        )
        val passport = passport(null).copy(
            driversLicense = DSecret.DriversLicense(expirationDate = "2026-12-01"),
        )

        assertNull(check(license, now))
        assertNull(check(passport, now))
    }

    @Test
    fun `a card that expires this month is expiring at the start of the next month`() {
        val card = createSecret(
            id = "card",
            type = DSecret.Type.Card,
            card = DSecret.Card(
                expMonth = "11",
                expYear = "26",
            ),
        )

        val expiring = check(card, now)

        assertEquals(LocalDate(2026, 12, 1).atStartOfDayIn(timeZone), expiring)
    }

    @Test
    fun `a card that expires in more than 3 months is not expiring`() {
        val card = createSecret(
            id = "card",
            type = DSecret.Type.Card,
            card = DSecret.Card(
                expMonth = "06",
                expYear = "2027",
            ),
        )

        assertNull(check(card, now))
    }

    private fun license(
        expirationDate: String?,
    ) = createSecret(
        id = "license",
        type = DSecret.Type.DriversLicense,
    ).copy(
        driversLicense = DSecret.DriversLicense(
            licenseNumber = "L0246813",
            expirationDate = expirationDate,
        ),
    )

    private fun passport(
        expirationDate: String?,
    ) = createSecret(
        id = "passport",
        type = DSecret.Type.Passport,
    ).copy(
        passport = DSecret.Passport(
            passportNumber = "0F1234567",
            expirationDate = expirationDate,
        ),
    )
}
