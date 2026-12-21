package com.artemchep.keyguard.common.service.crypto

import com.artemchep.keyguard.nativecrypto.NativeCryptoOpenPgp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant

class GpgOpenPgpRingSelectionTest {
    @Test
    fun `encryption counts the union of email and key ID recipients after resolving duplicates`() {
        val limit = NativeCryptoOpenPgp.MAX_KEY_DOCUMENTS_PER_REQUEST
        val rings = List(limit + 1, ::recipient)
        val vault = vault(*rings.toTypedArray())
        val keyIds = rings.take(limit).map(GpgOpenPgpRing::primaryKeyId)
        fun recipients(email: String): List<GpgOpenPgpRing>? {
            val selection = selectGpgOpenPgpEncryptionRecipients(
                vault = vault,
                selectedRings = rings,
                recipientEmails = listOf(email),
                keyIds = keyIds,
            )
            return assertIs<GpgOpenPgpRecipientSelection.Resolved>(selection).recipientsIncludingSignerOrNull(null)
        }

        assertEquals(rings.take(limit), recipients("user-0@example.test"))
        assertNull(recipients("user-$limit@example.test"))
    }

    @Test
    fun `a distinct encryption capable signer needs room in the final recipient set`() {
        val rings = List(NativeCryptoOpenPgp.MAX_KEY_DOCUMENTS_PER_REQUEST, ::recipient)
        val full = GpgOpenPgpRecipientSelection.Resolved(rings)
        val signer = ring("signer", "F".repeat(40), "signer@example.test", canEncrypt = true)
        val signOnly = signer.copy(info = signer.info.copy(canEncrypt = false))
        assertEquals(rings, full.recipientsIncludingSignerOrNull(rings.last()))
        assertEquals(rings, full.recipientsIncludingSignerOrNull(signOnly))
        assertNull(full.recipientsIncludingSignerOrNull(signer))
        val partial = GpgOpenPgpRecipientSelection.Resolved(rings.dropLast(1))
        assertEquals(rings, partial.recipientsIncludingSignerOrNull(rings.last()))
    }

    @Test
    fun `encryption keeps the email recipient alongside an explicit key ID`() {
        val alice = ring("alice", FIRST_FINGERPRINT, "alice@example.test", canEncrypt = true)
        val bob = ring("bob", SECOND_FINGERPRINT, "bob@example.test", canEncrypt = true)
        val signer = ring("signer", THIRD_FINGERPRINT, "signer@example.test")
        val vault = vault(alice, bob, signer)
        val emails = listOf("alice@example.test")
        val keyIds = listOf(bob.primaryKeyId)
        val lookup = resolveGpgOpenPgpRecipients(emails, keyIds, vault.rings)
        val operations = listOf(
            GpgOpenPgpOperationKind.GET_KEY_IDS,
            GpgOpenPgpOperationKind.ENCRYPT,
            GpgOpenPgpOperationKind.SIGN_AND_ENCRYPT,
        )
        for (kind in operations) {
            val selected = resolveGpgOpenPgpAutomaticSelection(
                kind = kind,
                vault = vault,
                signKeyId = signer.primaryKeyId.takeIf { kind == GpgOpenPgpOperationKind.SIGN_AND_ENCRYPT },
                exportKeyId = null,
                recipientResolution = lookup,
            )
            val selection = selectGpgOpenPgpEncryptionRecipients(
                vault = vault,
                selectedRings = requireNotNull(selected),
                recipientEmails = emails,
                keyIds = keyIds,
            )
            val recipients = assertIs<GpgOpenPgpRecipientSelection.Resolved>(selection).recipients
            assertEquals(listOf("alice", "bob"), recipients.map { it.cipherId }.sorted(), kind.name)
        }
    }

    @Test
    fun `mixed recipient approval must cover every email and key ID`() {
        val alice = ring("alice", FIRST_FINGERPRINT, "alice@example.test", canEncrypt = true)
        val bob = ring("bob", SECOND_FINGERPRINT, "bob@example.test", canEncrypt = true)
        val other = ring("other", THIRD_FINGERPRINT, "alice@example.test", canEncrypt = true)
        val vault = vault(alice, bob, other)
        fun select(vararg approved: GpgOpenPgpRing) = selectGpgOpenPgpEncryptionRecipients(
            vault = vault,
            selectedRings = approved.toList(),
            recipientEmails = listOf("alice@example.test"),
            keyIds = listOf(bob.primaryKeyId),
        )

        val selected = assertIs<GpgOpenPgpRecipientSelection.Resolved>(select(alice, bob))
        assertEquals(setOf(alice, bob), selected.recipients.toSet())
        assertIs<GpgOpenPgpRecipientSelection.RequestedKeyUnavailable>(select(alice))
        assertIs<GpgOpenPgpRecipientSelection.RequestedKeyUnavailable>(select(bob))
        assertIs<GpgOpenPgpRecipientSelection.RequestedKeyUnavailable>(select(alice, bob, other))
    }

    @Test
    fun `a recipient addressed by both email and key ID is included once`() {
        val alice = ring("alice", FIRST_FINGERPRINT, "alice@example.test", canEncrypt = true)
        val other = ring("other", SECOND_FINGERPRINT, "other@example.test", canEncrypt = true)
        val selection = selectGpgOpenPgpEncryptionRecipients(
            vault = vault(alice, other),
            selectedRings = listOf(alice, other),
            recipientEmails = listOf("ALICE@EXAMPLE.TEST"),
            keyIds = listOf(alice.primaryKeyId),
        )
        assertEquals(listOf(alice), assertIs<GpgOpenPgpRecipientSelection.Resolved>(selection).recipients)
    }

    @Test
    fun `an email alone still allows a manually chosen replacement while a key ID constrains encryption`() {
        val alice = ring("alice", FIRST_FINGERPRINT, "alice@example.test", canEncrypt = true)
        val bob = ring("bob", SECOND_FINGERPRINT, "bob@example.test", canEncrypt = true)
        val vault = vault(alice, bob)
        val manual = selectGpgOpenPgpEncryptionRecipients(
            vault = vault,
            selectedRings = listOf(alice),
            recipientEmails = listOf("unknown@example.test"),
            keyIds = emptyList(),
        )
        assertEquals(listOf(alice), assertIs<GpgOpenPgpRecipientSelection.Resolved>(manual).recipients)

        val explicit = selectGpgOpenPgpEncryptionRecipients(
            vault = vault,
            selectedRings = vault.rings,
            recipientEmails = emptyList(),
            keyIds = listOf(bob.primaryKeyId),
        )
        assertEquals(listOf(bob), assertIs<GpgOpenPgpRecipientSelection.Resolved>(explicit).recipients)
    }

    @Test
    fun `v6 rings are selected by their parsed high-order key ID`() {
        val fingerprint = "FEDCBA9876543210" + "A".repeat(48)
        val original = ring("v6", fingerprint, "v6@example.test")
        val ring = original.copy(info = original.info.copy(keyId = "FEDCBA9876543210"))
        val keyId = 0xFEDCBA9876543210uL.toLong()
        assertEquals(keyId, ring.primaryKeyId)
        assertEquals(setOf(keyId), ring.allKeyIds)
        assertEquals(
            listOf(ring),
            gpgOpenPgpApprovalCandidates(
                kind = GpgOpenPgpOperationKind.GET_SIGN_KEY_ID,
                vault = vault(ring),
                requestedEmails = emptyList(),
                keyIds = listOf(keyId),
                preferredKeyIds = emptyList(),
            ),
        )
    }

    @Test
    fun `preferred signing key does not narrow an unconstrained chooser`() {
        val first = ring(
            cipherId = "first",
            fingerprint = FIRST_FINGERPRINT,
            email = "first@example.test",
        )
        val second = ring(
            cipherId = "second",
            fingerprint = SECOND_FINGERPRINT,
            email = "second@example.test",
        )

        val candidates = gpgOpenPgpApprovalCandidates(
            kind = GpgOpenPgpOperationKind.GET_SIGN_KEY_ID,
            vault = vault(first, second),
            requestedEmails = emptyList(),
            keyIds = emptyList(),
            preferredKeyIds = listOf(first.primaryKeyId),
        )

        assertEquals(
            listOf("first", "second"),
            candidates.map(GpgOpenPgpRing::cipherId),
        )
    }

    @Test
    fun `colliding v4 and v6 key IDs retain both approval candidates`() {
        val id = "FEDCBA9876543210"
        val legacy = ring("v4", "A".repeat(24) + id, "v4@example.test")
        val modern = ring("v6", id + "B".repeat(48), "v6@example.test")
        val candidates = gpgOpenPgpApprovalCandidates(
            kind = GpgOpenPgpOperationKind.GET_SIGN_KEY_ID,
            vault = vault(legacy, modern),
            requestedEmails = emptyList(),
            keyIds = listOf(id.toULong(16).toLong()),
        )
        assertEquals(listOf(legacy, modern), candidates)
    }

    @Test
    fun `preferred signing key augments email matches without admitting unrelated keys`() {
        val emailMatch = ring(
            cipherId = "email-match",
            fingerprint = FIRST_FINGERPRINT,
            email = "alice@example.test",
        )
        val preferred = ring(
            cipherId = "preferred",
            fingerprint = SECOND_FINGERPRINT,
            email = "other@example.test",
        )
        val unrelated = ring(
            cipherId = "unrelated",
            fingerprint = THIRD_FINGERPRINT,
            email = "unrelated@example.test",
        )

        val candidates = gpgOpenPgpApprovalCandidates(
            kind = GpgOpenPgpOperationKind.GET_SIGN_KEY_ID,
            vault = vault(emailMatch, preferred, unrelated),
            requestedEmails = listOf("alice@example.test"),
            keyIds = emptyList(),
            preferredKeyIds = listOf(preferred.primaryKeyId),
        )

        assertEquals(
            listOf("email-match", "preferred"),
            candidates.map(GpgOpenPgpRing::cipherId),
        )
    }

    @Test
    fun `missing and unusable preferred signing keys are not offered`() {
        val available = ring(
            cipherId = "available",
            fingerprint = FIRST_FINGERPRINT,
            email = "alice@example.test",
        )
        val unusable = ring(
            cipherId = "unusable",
            fingerprint = SECOND_FINGERPRINT,
            email = "other@example.test",
            hasSigningPrivateMaterial = false,
        )

        val candidates = gpgOpenPgpApprovalCandidates(
            kind = GpgOpenPgpOperationKind.GET_SIGN_KEY_ID,
            vault = vault(available, unusable),
            requestedEmails = listOf("alice@example.test"),
            keyIds = emptyList(),
            preferredKeyIds = listOf(unusable.primaryKeyId, MISSING_KEY_ID),
        )

        assertEquals(
            listOf("available"),
            candidates.map(GpgOpenPgpRing::cipherId),
        )
    }

    private fun recipient(index: Int) = ring(
        cipherId = "key-$index",
        fingerprint = (index + 1).toString(16).padStart(40, '0'),
        email = "user-$index@example.test",
        canEncrypt = true,
    )

    private fun vault(
        vararg rings: GpgOpenPgpRing,
    ) = GpgOpenPgpVault(
        session = null,
        rings = rings.toList(),
        certificationAuthorities = emptyList(),
    )

    private fun ring(
        cipherId: String,
        fingerprint: String,
        email: String,
        hasSigningPrivateMaterial: Boolean = true,
        canEncrypt: Boolean = false,
    ) = GpgOpenPgpRing(
        accountId = "account",
        cipherId = cipherId,
        name = cipherId,
        info = GpgPublicKeyInfo(
            fingerprint = fingerprint,
            keyId = requireNotNull(fingerprint.gpgKeyIdFromFingerprintOrNull()),
            algorithm = "EdDSA",
            bitStrength = 255,
            userIds = listOf("$cipherId <$email>"),
            emails = listOf(email),
            createdAt = null,
            expiresAt = null,
            revoked = false,
            canSign = true,
            canEncrypt = canEncrypt,
            publicKeyArmored = "public-$cipherId",
            subKeys = emptyList(),
        ),
        hasSigningPrivateMaterial = hasSigningPrivateMaterial,
        hasDecryptionPrivateMaterial = false,
        privateKeyArmored = "private-$cipherId".takeIf { hasSigningPrivateMaterial },
        now = NOW,
    )

    private companion object {
        val NOW = Instant.fromEpochMilliseconds(1_000L)
        const val FIRST_FINGERPRINT = "0000000000000000000000000000000000000001"
        const val SECOND_FINGERPRINT = "0000000000000000000000000000000000000002"
        const val THIRD_FINGERPRINT = "0000000000000000000000000000000000000003"
        const val MISSING_KEY_ID = 4L
    }
}
