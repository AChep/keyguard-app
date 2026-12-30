package com.artemchep.keyguard.common.model.create

import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import arrow.optics.optics
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.platform.LeUri
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.io.Source
import kotlin.time.Instant

@optics
data class CreateRequest(
    val ownership: Ownership? = null,
    val ownership2: Ownership2? = null,
    val merge: Merge? = null,
    val title: String? = null,
    val note: String? = null,
    val favorite: Boolean? = null,
    val reprompt: Boolean? = null,
    /** Null preserves the existing icon; [KeePassIcon.Key] restores the default. */
    val customIcon: KeePassIcon? = null,
    val iconImage: EntryImage? = null,
    val uris: PersistentList<DSecret.Uri> = persistentListOf(),
    val links: PersistentList<DSecret.Link> = persistentListOf(),
    val fido2Credentials: PersistentList<DSecret.Login.Fido2Credentials> = persistentListOf(),
    val fields: PersistentList<DSecret.Field> = persistentListOf(),
    val tags: PersistentList<String> = persistentListOf(),
    val attachments: PersistentList<Attachment> = persistentListOf(),
    // types
    val type: DSecret.Type? = null,
    val login: Login = Login(),
    val card: Card = Card(),
    val identity: Identity = Identity(),
    val sshKey: SshKey = SshKey(),
    val bankAccount: BankAccount = BankAccount(),
    val driversLicense: DriversLicense = DriversLicense(),
    val passport: Passport = Passport(),
    val gpgKey: GpgKey = GpgKey(),
    /** Written as its document, so an import keeps the keys this version does not read. */
    val environment: EnvironmentPayload.Decoded? = null,
    /** Null preserves the existing archive state; a new item is then not archived. */
    val archivedDate: Instant? = null,
    /** Null preserves the existing trash state; a new item is then not trashed. */
    val deletedDate: Instant? = null,
    // other
    val now: Instant,
    val draftLease: String? = null,
    val expectedVersion: CipherVersion? = null,
    val copyOfDeleted: DeletedItem? = null,
    /** Revalidate a temporary source after waiting for storage and immediately before writing. */
    val checkBeforeCommit: (() -> Unit)? = null,
) {
    companion object;

    @optics
    data class Ownership(
        val accountId: String?,
        val folderId: String?,
        val organizationId: String?,
        val collectionIds: Set<String>,
    ) {
        companion object;
    }

    @optics
    data class Ownership2(
        val accountId: String?,
        val folder: FolderInfo,
        val organizationId: String?,
        val collectionIds: Set<String>,
    ) {
        companion object;
    }

    @optics
    data class Merge(
        val sources: List<EditSource<DSecret, CipherVersion>>,
        val postAction: PostAction?,
    ) {
        companion object;

        enum class PostAction {
            ARCHIVE,
            TRASH,
        }
    }

    @optics
    sealed interface Attachment {
        companion object;

        val id: String

        @optics
        data class Remote(
            override val id: String,
            val name: String,
        ) : Attachment {
            companion object
        }

        @optics
        data class Local(
            override val id: String,
            val uri: LeUri,
            val name: String,
            val size: Long? = null,
            val keyBase64: String? = null,
            /** An in-memory selection has no file to open or delete at [uri]. Only used during this save. */
            val openSource: (suspend () -> Source)? = null,
        ) : Attachment {
            companion object
        }

        /**
         * A file already encrypted with [keyBase64] into the pending uploads
         * of the cipher's account, e.g. by an import that must never write
         * its plaintext to disk. Saving the cipher takes [file] over: a
         * failed save deletes it, so it must be new to the vault, staged for
         * this save alone.
         */
        @optics
        data class Staged(
            override val id: String,
            val name: String,
            val keyBase64: String,
            val file: PendingUploadFile,
        ) : Attachment {
            companion object
        }
    }

    @optics
    data class Login(
        val username: String? = null,
        val password: String? = null,
        val totp: String? = null,
    ) {
        companion object;
    }

    @optics
    data class Card(
        val cardholderName: String? = null,
        val brand: String? = null,
        val number: String? = null,
        val fromMonth: String? = null,
        val fromYear: String? = null,
        val expMonth: String? = null,
        val expYear: String? = null,
        val code: String? = null,
    ) {
        companion object;
    }

    @optics
    data class Identity(
        val title: String? = null,
        val firstName: String? = null,
        val middleName: String? = null,
        val lastName: String? = null,
        val address1: String? = null,
        val address2: String? = null,
        val address3: String? = null,
        val city: String? = null,
        val state: String? = null,
        val postalCode: String? = null,
        val country: String? = null,
        val company: String? = null,
        val email: String? = null,
        val phone: String? = null,
        val ssn: String? = null,
        val username: String? = null,
        val passportNumber: String? = null,
        val licenseNumber: String? = null,
    ) {
        companion object;
    }

    @optics
    data class SshKey(
        val privateKey: String? = null,
        val publicKey: String? = null,
        val fingerprint: String? = null,
        val certificate: String? = null,
        val bookmarks: PersistentList<DSecret.SshKey.Bookmark> = persistentListOf(),
    ) {
        companion object;
    }

    @optics
    data class BankAccount(
        val bankName: String? = null,
        val nameOnAccount: String? = null,
        val accountType: String? = null,
        val accountNumber: String? = null,
        val routingNumber: String? = null,
        val branchNumber: String? = null,
        val pin: String? = null,
        val swiftCode: String? = null,
        val iban: String? = null,
        val bankContactPhone: String? = null,
    ) {
        companion object;
    }

    @optics
    data class DriversLicense(
        val firstName: String? = null,
        val middleName: String? = null,
        val lastName: String? = null,
        val dateOfBirth: String? = null,
        val licenseNumber: String? = null,
        val issuingCountry: String? = null,
        val issuingState: String? = null,
        val issueDate: String? = null,
        val expirationDate: String? = null,
        val issuingAuthority: String? = null,
        val licenseClass: String? = null,
    ) {
        companion object;
    }

    @optics
    data class Passport(
        val surname: String? = null,
        val givenName: String? = null,
        val dateOfBirth: String? = null,
        val sex: String? = null,
        val birthPlace: String? = null,
        val nationality: String? = null,
        val issuingCountry: String? = null,
        val passportNumber: String? = null,
        val passportType: String? = null,
        val nationalIdentificationNumber: String? = null,
        val issuingAuthority: String? = null,
        val issueDate: String? = null,
        val expirationDate: String? = null,
    ) {
        companion object;
    }

    @optics
    data class GpgKey(
        val privateKeyArmored: String? = null,
        val publicKeyArmored: String? = null,
        val fingerprint: String? = null,
        val metadata: GpgAgentKeyMetadata? = null,
    ) {
        companion object;
    }
}
