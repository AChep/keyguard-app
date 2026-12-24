package com.artemchep.keyguard.common.service.crypto

// Numeric OpenPGP public-key algorithm ids (RFC 4880 + later additions).
// Names match the native core's `algorithm_name` in openpgp/crypto/keygrip.rs.
// Hard-coded so the domain mapping is independent of parser implementation details.
internal fun gpgAlgorithmName(
    algorithm: Int,
): String = when (algorithm) {
    1, 2, 3 -> "RSA"
    16, 20 -> "ELGAMAL"
    17 -> "DSA"
    18 -> "ECDH"
    19 -> "ECDSA"
    22 -> "EDDSA"
    25 -> "X25519"
    26 -> "X448"
    27 -> "ED25519"
    28 -> "ED448"
    else -> RFC_9980_ALGORITHM_NAMES.getOrNull(algorithm - RFC_9980_FIRST_ALGORITHM)
        ?: "ALGO_$algorithm"
}

// RFC 9980 post-quantum algorithm ids, consecutive from 30.
private const val RFC_9980_FIRST_ALGORITHM = 30
private val RFC_9980_ALGORITHM_NAMES = listOf(
    "ML-DSA-65+ED25519",
    "ML-DSA-87+ED448",
    "SLH-DSA-SHAKE-128S",
    "SLH-DSA-SHAKE-128F",
    "SLH-DSA-SHAKE-256S",
    "ML-KEM-768+X25519",
    "ML-KEM-1024+X448",
)

internal fun extractGpgUserIdEmail(
    userId: String,
): String? = if (!userId.hasValidUnicodeScalars()) {
    // Checked once up front; the substrings below split at BMP delimiters, so
    // they cannot introduce a broken surrogate pair.
    null
} else if (userId.isValidGpgMailboxStructure()) {
    userId
} else {
    // OpenPGP User IDs have no required internal structure. For deriving an
    // address, follow Sequoia's anchored "Conventional User ID" shape instead
    // of recovering an address from malformed or ambiguous text.
    val addressStart = userId.lastIndexOf('<')
    userId.takeIf { it.endsWith('>') && addressStart >= 0 }
        ?.substring(addressStart + 1, userId.lastIndex)
        ?.takeIf(String::isValidGpgMailboxStructure)
        ?.takeIf {
            userId.substring(0, addressStart).isValidGpgUserIdAddressPrefix()
        }
}

/** Normalizes an input that is already specified to be a bare mailbox. */
fun normalizeGpgMailboxAddress(
    address: String,
): String? = address
    .trim()
    .takeIf(String::isValidGpgMailboxAddress)
    ?.lowercase()

fun normalizeGpgUserIdEmail(
    userId: String,
): String? = extractGpgUserIdEmail(userId)
    ?.lowercase()

private fun String.isValidGpgMailboxAddress(): Boolean =
    hasValidUnicodeScalars() && isValidGpgMailboxStructure()

/** Requires the receiver to already be a valid Unicode scalar sequence. */
private fun String.isValidGpgMailboxStructure(): Boolean {
    val separator = indexOf('@')
    return separator > 0 &&
            separator == lastIndexOf('@') &&
            substring(0, separator).isValidGpgDotAtom() &&
            substring(separator + 1).isValidGpgDotAtom()
}

private fun String.isValidGpgDotAtom(): Boolean =
    split('.').all { atom ->
        atom.isNotEmpty() && atom.all(Char::isGpgAtext)
    }

private fun Char.isGpgAtext(): Boolean =
    this in 'A'..'Z' ||
            this in 'a'..'z' ||
            this in '0'..'9' ||
            this in GPG_ATEXT_PUNCTUATION ||
            code >= GPG_NON_ASCII_CODE_POINT_START && !isISOControl()

// The only caller has already validated the whole User ID, and the prefix is
// split at a BMP delimiter, so no surrogate pair can be broken here.
private fun String.isValidGpgUserIdAddressPrefix(): Boolean {
    val value = trim { it == ' ' }
    return value.all(Char::isGpgNameChar) ||
        // A name may end with exactly one parenthesized comment.
        value.takeIf { it.endsWith(')') }
            ?.lastIndexOf('(')
            ?.takeIf { commentStart -> commentStart >= 0 }
            ?.let { commentStart ->
                val comment = value.substring(commentStart + 1, value.lastIndex)
                comment.all(Char::isGpgCommentChar) &&
                    value.substring(0, commentStart)
                        .trimEnd { it == ' ' }
                        .all(Char::isGpgNameChar)
            } == true
}

private fun Char.isGpgNameChar(): Boolean =
    !isISOControl() && this != '<' && this != '>'

private fun Char.isGpgCommentChar(): Boolean =
    !isISOControl() && this != '(' && this != ')'

private const val GPG_ATEXT_PUNCTUATION = "!#$%&'*+-/=?^_`{|}~"
private const val GPG_NON_ASCII_CODE_POINT_START = 0x80
