package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.util.hexToByteArray
import com.artemchep.keyguard.common.util.toHex

/** 32 bytes, as both apps make a credential ID. */
internal val CBOR_CREDENTIAL_ID = ByteArray(32) { (it + 0xa0).toByte() }
internal val CBOR_CREDENTIAL_ID_HEX = CBOR_CREDENTIAL_ID.toHex()
internal val CBOR_USER_HANDLE = ByteArray(16) { (it + 1).toByte() }
internal val CBOR_CRED_RANDOM = ByteArray(32) { (it * 3).toByte() }

/** 2026-07-26T10:00:00Z. */
internal const val CBOR_CREATED = 1_785_060_000L

/** The order of P-256, the first scalar past the last valid one. */
internal val P256_ORDER = "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551".hexToByteArray()

/** The x of the base point of P-256: the public key of the scalar 1. */
internal val P256_GENERATOR_X = "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296".hexToByteArray()

/** Leaves a member out of a passkey map; `null` writes a CBOR null. */
internal object CborAbsent

/** Bytes written into the CBOR as they are. */
internal class CborRaw(
    val bytes: ByteArray,
)

/** The bytes as an array of byte values, as both apps write a byte array. */
internal fun ByteArray.cborUints(): List<Int> = map { it.toInt() and 0xff }

/** A P-256 scalar as PKCS#8 without its public key, the form the import builds. */
internal fun p256Pkcs8WithoutPublicKey(
    d: ByteArray = PASSKEY_P256_D,
): ByteArray = "3041020100301306072a8648ce3d020106082a8648ce3d030107042730250201010420".hexToByteArray() + d

/**
 * A passkey map as Android Password Store 2 writes one for `example.com`,
 * with kotlinx CBOR: byte arrays as arrays of byte values, every member,
 * `null` for an absent name. Each of the [members] replaces the one of its
 * name or comes last; [CborAbsent] leaves it out.
 */
internal fun apsPasskeyMap(
    vararg members: Pair<String, Any?>,
): Map<String, Any?> = linkedMapOf<String, Any?>(
    "id" to CBOR_CREDENTIAL_ID.cborUints(),
    "rp" to linkedMapOf("id" to "example.com", "name" to "Example"),
    "user" to linkedMapOf(
        "id" to CBOR_USER_HANDLE.cborUints(),
        "name" to "alice",
        "display_name" to "Alice",
        "reveal_name" to false,
    ),
    "sign_count" to 0,
    "alg" to -7,
    "private_key" to PASSKEY_P256_D.cborUints(),
    "created" to CBOR_CREATED,
    "zone" to "Europe/Berlin",
).withMembers(members)

/** Line 1 of an Android Password Store passkey entry: the base64url of its CBOR, unpadded. */
internal fun apsPasskeyLine(
    vararg members: Pair<String, Any?>,
): String = cborOf(apsPasskeyMap(*members)).toBase64Url()

/**
 * A passkey map as Passless writes one for `example.com`: a software ES256
 * key, with the members of [apsPasskeyMap] Passless has, and its own.
 */
internal fun passlessPasskeyMap(
    vararg members: Pair<String, Any?>,
): Map<String, Any?> = linkedMapOf<String, Any?>(
    "id" to CBOR_CREDENTIAL_ID.cborUints(),
    "rp" to linkedMapOf("id" to "example.com", "name" to null),
    "user" to linkedMapOf(
        "id" to CBOR_USER_HANDLE.cborUints(),
        "name" to "alice",
        "display_name" to "Alice",
    ),
    "sign_count" to 42,
    "alg" to -7,
    "private_key" to PASSKEY_P256_D.cborUints(),
    "key_provider" to null,
    "key_format_version" to null,
    "created" to CBOR_CREATED,
    "discoverable" to true,
    "backup_state" to "notEligible",
    "extensions" to linkedMapOf(
        "cred_protect" to 1,
        "hmac_secret" to true,
        "cred_random" to CBOR_CRED_RANDOM.cborUints(),
    ),
).withMembers(members)

private fun LinkedHashMap<String, Any?>.withMembers(
    members: Array<out Pair<String, Any?>>,
): Map<String, Any?> = apply {
    members.forEach { (name, value) ->
        if (value === CborAbsent) remove(name) else put(name, value)
    }
}

/**
 * A small CBOR writer for test vectors, independent of the one under test:
 * definite lengths and the shortest head. Writes `null`, booleans, [Int] and
 * [Long], text, byte strings, lists, maps in their order, and [CborRaw].
 */
internal fun cborOf(
    value: Any?,
): ByteArray = mutableListOf<Byte>()
    .apply { writeCbor(value) }
    .toByteArray()

private fun MutableList<Byte>.writeCbor(
    value: Any?,
) {
    when (value) {
        is List<*> -> {
            cborHead(4, value.size.toLong())
            value.forEach { writeCbor(it) }
        }

        is Map<*, *> -> {
            cborHead(5, value.size.toLong())
            value.forEach { (key, item) ->
                writeCbor(key)
                writeCbor(item)
            }
        }

        is CborRaw -> addAll(value.bytes.toList())
        else -> writeCborScalar(value)
    }
}

private fun MutableList<Byte>.writeCborScalar(
    value: Any?,
) {
    when (value) {
        null -> add(0xf6.toByte())
        true -> add(0xf5.toByte())
        false -> add(0xf4.toByte())
        is Int -> writeCborScalar(value.toLong())
        is Long -> if (value >= 0) cborHead(0, value) else cborHead(1, -1 - value)
        is String -> writeCborString(3, value.encodeToByteArray())
        is ByteArray -> writeCborString(2, value)
        else -> error("No CBOR for $value")
    }
}

/** A byte string or a text, by [major] type. */
private fun MutableList<Byte>.writeCborString(
    major: Int,
    bytes: ByteArray,
) {
    cborHead(major, bytes.size.toLong())
    addAll(bytes.toList())
}

/** The head of an item: its major type, and its argument in the fewest bytes. */
private fun MutableList<Byte>.cborHead(
    major: Int,
    argument: Long,
) {
    val count = when {
        argument < 24 -> 0
        argument <= 0xff -> 1
        argument <= 0xffff -> 2
        argument <= 0xffff_ffffL -> 4
        else -> 8
    }
    val info = when (count) {
        0 -> argument.toInt()
        1 -> 24
        2 -> 25
        4 -> 26
        else -> 27
    }
    add(((major shl 5) or info).toByte())
    for (index in count - 1 downTo 0) {
        add((argument ushr (8 * index)).toByte())
    }
}
