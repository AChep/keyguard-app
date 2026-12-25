package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import org.jetbrains.compose.resources.PluralStringResource

/**
 * One count line of the review or the result. Every platform renders these
 * lines rather than its own list, so a new kind of item reaches all of them.
 */
data class ImportCountLine(
    val kind: Kind,
    val count: Int,
    val res: PluralStringResource,
) {
    enum class Kind {
        Login,
        Passkey,
        Otp,
        Card,
        Identity,
        BankAccount,
        DriversLicense,
        Passport,
        Note,
        SshKey,
        GpgKey,
        Environment,
        Folder,
        Skipped,
    }
}

/**
 * The count lines of the review, leaving out the kinds it has none of.
 */
// One entry per kind.
@Suppress("LongMethod")
fun ImportState.Stage.Review.countLines(): List<ImportCountLine> = listOf(
    ImportCountLine(
        kind = ImportCountLine.Kind.Login,
        count = counts.loginCount,
        res = Res.plurals.import_review_logins_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Passkey,
        count = counts.passkeyCount,
        res = Res.plurals.import_review_passkeys_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Otp,
        count = counts.otpCount,
        res = Res.plurals.import_review_otp_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Card,
        count = counts.cardCount,
        res = Res.plurals.import_review_cards_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Identity,
        count = counts.identityCount,
        res = Res.plurals.import_review_identities_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.BankAccount,
        count = counts.bankAccountCount,
        res = Res.plurals.import_review_bank_accounts_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.DriversLicense,
        count = counts.driversLicenseCount,
        res = Res.plurals.import_review_drivers_licenses_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Passport,
        count = counts.passportCount,
        res = Res.plurals.import_review_passports_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Note,
        count = counts.noteCount,
        res = Res.plurals.import_review_notes_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.SshKey,
        count = counts.sshKeyCount,
        res = Res.plurals.import_review_ssh_keys_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.GpgKey,
        count = counts.gpgKeyCount,
        res = Res.plurals.import_review_gpg_keys_note,
    ),
    ImportCountLine(
        kind = ImportCountLine.Kind.Environment,
        count = counts.environmentCount,
        res = Res.plurals.import_review_environments_note,
    ),
    folderCountLine(folderCount),
).filter { it.count > 0 }

/**
 * The count lines of the result, leaving out the kinds it has none of. The
 * folders line is the whole result of a folders-only import, whose item
 * sentence legitimately reads zero.
 */
fun ImportState.Stage.Done.countLines(): List<ImportCountLine> = listOfNotNull(
    folderCountLine(folderCount),
    skipped?.let(::skippedCountLine),
).filter { it.count > 0 }

/**
 * The line of the items a commit left out, by why it did.
 */
internal fun skippedCountLine(
    skipped: CommitImportPlanResult.Skipped,
) = ImportCountLine(
    kind = ImportCountLine.Kind.Skipped,
    count = skipped.count,
    res = when (skipped.reason) {
        CommitImportPlanResult.Skipped.Reason.KindNotInFormat -> Res.plurals.skipped_unsupported_item_types_note
    },
)

private fun folderCountLine(count: Int) = ImportCountLine(
    kind = ImportCountLine.Kind.Folder,
    count = count,
    res = Res.plurals.import_review_folders_note,
)
