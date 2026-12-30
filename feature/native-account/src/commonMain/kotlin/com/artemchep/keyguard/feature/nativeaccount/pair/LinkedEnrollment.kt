package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis

class LinkedSender(
    val account: Account,
    val person: Id,
    val device: Id,
)

/**
 * Same-person enrollment after an authenticated grant. The App Link adapter checks both link
 * identities, the password-protected receiving key and the grant deadline. Here the account's
 * own keys authenticate the exact offer and the introduction returned for that grant.
 */
class LinkedEnrollment(private val primitives: Primitives) {
    private val codec = Statements(primitives)
    private val writer = StatementWriter(primitives)

    fun signOffer(
        key: PersonSigningKey,
        digest: ByteArray,
    ): ByteArray = primitives.signPerson(key, OFFER, digest)

    /** On success the caller installs and wipes [secrets]. On failure it still owns them. */
    @Suppress("LongParameterList")
    fun join(
        sender: LinkedSender,
        history: PairingSnapshot,
        digest: ByteArray,
        proof: PublicBytes,
        device: JoiningDevice,
        secrets: PersonSecrets,
        signingKeyOf: (ByteArray) -> SigningKey,
        onRefused: (PairingFailure) -> Nothing,
    ): PairingEnd.Joined {
        require(fitsPairingSizes(history.indices.map(history::length)))
        val records = indexed(history.size) { codec.read(history[it]) }
        val checked = when (val result = AccountCheck(primitives).linked(records, sender)) {
            is AccountCheck.RecoverResult.Checked -> result
            is AccountCheck.RecoverResult.Failed -> onRefused(result.failure)
        }
        val source = records.first { it is Read.Ok && it.value.id == sender.device } as Read.Ok
        val fields = source.value.fields.kind as DeviceAddFields
        require(primitives.verifyPerson(fields.publicKey, OFFER, digest, proof))
        val keys = checked.makers.getValue(sender.person).keys
        require(primitives.fits(secrets, keys))
        val acct = sender.account.host
        val basis = statementBasis(checked.holdings)
        val prev = writer.deviceAddPrev(acct, sender.person, basis.n, basis.prev)
        val minimum = checked.holdings.state.minimumVersion
        require(writer.deviceAddFits(acct, sender.person, basis.n, prev, device))
        val half = requireNotNull(writer.deviceAddHalf(acct, sender.person, basis.n, prev, device, minimum))
        val key = personSigningKey(primitives, secrets.signingSeed, signingKeyOf(secrets.signingSeed))
        val signer = PersonSigner(key, keys.signKey, keys.sealKey, keys.pqSignKey)
        val added = requireNotNull(writer.finishDeviceAdd(half, signer, minimum))
        return PairingEnd.Joined(
            sender.account.type,
            acct,
            sender.person,
            PairingHistory(acct, history.view(), checked.checks),
            added,
            secrets,
        )
    }

    fun signReply(
        key: PersonSigningKey,
        digest: ByteArray,
        statement: Id,
    ): ByteArray = primitives.signPerson(key, REPLY, digest + statement.toByteArray())

    /** Caller still applies the ordinary intake rules against current holdings. */
    fun introduction(
        sender: LinkedSender,
        personKey: PersonPublicKey,
        digest: ByteArray,
        statement: ByteArray,
        proof: PublicBytes,
    ): PairingEnd.Added {
        val read = requireNotNull((codec.read(statement) as? Read.Ok)?.value)
        require(read.fields.common.acct == sender.account.host && read.by == sender.person)
        val fields = read.fields.kind as DeviceAddFields
        val signatures = Signatures(primitives)
        require(signatures.hasUsableKeys(read))
        require(primitives.verifyPerson(fields.publicKey, REPLY, digest + read.id.toByteArray(), proof))
        val checked = signatures.checkStatement(read, personKey)
        require(checked.person && checked.device)
        return PairingEnd.Added(FinishedStatement(statement, read.toStatement(checked)))
    }

    private companion object {
        const val OFFER = "sig/linked-offer/v1"
        const val REPLY = "sig/linked-reply/v1"
    }
}
