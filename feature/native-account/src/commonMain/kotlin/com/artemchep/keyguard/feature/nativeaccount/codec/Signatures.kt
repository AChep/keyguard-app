package com.artemchep.keyguard.feature.nativeaccount.codec

/**
 * What the signatures of a statement show.
 *
 * @property person `sig` is valid under the person's key.
 * @property device `deviceSig` of a `deviceAdd` is valid under the new device's two keys, the
 * `signKey` and `pqSignKey` its body carries; `false` for every other kind.
 */
data class StatementSignatures(
    val person: Boolean,
    val device: Boolean,
)

/**
 * Checks signatures and public keys, by the strict signature verification rules. Reading an
 * object checks none: a signature is checked when its key is there.
 * Each function returns what it found and records nothing.
 */
class Signatures(private val primitives: Primitives) {
    /** A `genesis` is signed with the keys it carries, and is checked with nothing else. */
    fun checkGenesis(statement: StatementObject): StatementSignatures {
        val genesis = statement.fields.kind as? GenesisFields
        val valid = genesis != null &&
            primitives.verifyPerson(genesis.publicKey, Labels.SIG_STATEMENT, statement.body, statement.signature)
        return StatementSignatures(person = valid, device = false)
    }

    /**
     * Checks [statement], of any kind but `genesis`, under [person], the keys of the statement
     * that made its `by`: `PSign(person, "sig/statement", body)`. Of a `deviceAdd`, the device's
     * signature is checked under the two keys it carries, `PSign(device, "sig/device-add",
     * body)`, and the person's over the body and the device's signature, `PSign(person,
     * "sig/device-add-person", body ‖ deviceSig)`.
     */
    fun checkStatement(
        statement: StatementObject,
        person: PersonPublicKey,
    ): StatementSignatures {
        val kind = statement.fields.kind
        val deviceSignature = statement.deviceSignature
        return when {
            kind is GenesisFields -> StatementSignatures(person = false, device = false)

            kind is DeviceAddFields && deviceSignature != null -> StatementSignatures(
                person = primitives.verifyPerson(
                    publicKey = person,
                    label = Labels.SIG_DEVICE_ADD_PERSON,
                    data = statement.body + deviceSignature.toByteArray(),
                    signature = statement.signature,
                ),
                device = primitives.verifyPerson(
                    publicKey = kind.publicKey,
                    label = Labels.SIG_DEVICE_ADD,
                    data = statement.body,
                    signature = deviceSignature,
                ),
            )

            else -> StatementSignatures(
                person = primitives.verifyPerson(person, Labels.SIG_STATEMENT, statement.body, statement.signature),
                device = false,
            )
        }
    }

    /** Checks [header] under [deviceSignKey], the `signKey` of its `dev`: `Sign(device, "sig/entry", body)`. */
    fun checkEntry(
        header: HeaderObject,
        deviceSignKey: PublicBytes,
    ): Boolean = primitives.verify(deviceSignKey, Labels.SIG_ENTRY, header.body, header.signature)

    /**
     * Checks [box] under [person], the keys of its person's `genesis` or `personAdd`:
     * `PSign(person, "sig/kit-box", body)`.
     */
    fun checkRecoveryBox(
        box: RecoveryBoxObject,
        person: PersonPublicKey,
    ): Boolean = primitives.verifyPerson(person, Labels.SIG_KIT_BOX, box.body, box.signature)

    /**
     * `true` if every public key [statement] carries is usable: a `signKey` by rule 2 of the
     * strict signatures, and a `sealKey` or a `sessionKey` as an X25519 key not of small order
     * followed by an ML-KEM-1024 key that passes the check of FIPS 203, section 7.2. A
     * `pqSignKey`, a person's or a device's, has no check beyond its size, which reading it
     * checked: every string of 1,952 bytes encodes an ML-DSA-65 key. A statement that fails is
     * malformed.
     */
    fun hasUsableKeys(statement: StatementObject): Boolean {
        val kind = statement.fields.kind
        if (kind is DeviceAddFields) return hasUsableKeys(kind.signKey, kind.sessionKey)
        return statement.personKeys()?.let { hasUsableKeys(it.signKey, it.sealKey) } ?: true
    }

    /** The caller has already checked both keys' lengths. */
    internal fun hasUsableKeys(
        signKey: PublicBytes,
        sealingKey: PublicBytes,
    ): Boolean {
        val sealing = sealingKey.toByteArray()
        val crypto = primitives.crypto
        return crypto.isUsablePublicKey(PublicKeyKind.Ed25519, signKey.toByteArray()) &&
            crypto.isUsablePublicKey(PublicKeyKind.X25519, sealing.copyOf(X25519_KEY_SIZE)) &&
            crypto.isUsablePublicKey(PublicKeyKind.MlKem1024, sealing.copyOfRange(X25519_KEY_SIZE, sealing.size))
    }
}
