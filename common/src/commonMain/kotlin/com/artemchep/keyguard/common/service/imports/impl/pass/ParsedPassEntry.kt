package com.artemchep.keyguard.common.service.imports.impl.pass

/**
 * What one decrypted pass or gopass entry holds, read by [parsePassEntry]
 * or, for a passkey file in CBOR, [parsePassPasskeyFileOrNull].
 */
internal data class ParsedPassEntry(
    /** The file name without `.gpg`. */
    val title: String,
    /** The folders above the entry, outermost first. */
    val folders: List<String>,
    val password: String? = null,
    val username: String? = null,
    /** The website addresses, in order, as written. */
    val uris: List<String> = emptyList(),
    /** A one-time password Keyguard can generate codes from. */
    val totp: String? = null,
    /** One-time password values Keyguard cannot generate codes from; they stay in the notes. */
    val invalidOtpCount: Int = 0,
    /** The passkeys of the entry, in line order, each once. */
    val passkeys: List<PassPasskey> = emptyList(),
    /** The passkeys Keyguard cannot use, such as one that does not read; they are counted. */
    val invalidPasskeyCount: Int = 0,
    /** The lines no member took, in order. */
    val notes: String? = null,
    /**
     * A passkey file of Android Password Store or Passless. Its file name is
     * the credential ID or one the user gave it, never the account.
     */
    val isPasskeyFile: Boolean = false,
) {
    /**
     * A login when it has a login value or a passkey, a secure note when it
     * has only notes, skipped when it has only passkeys Keyguard cannot use,
     * and otherwise a login with just its title.
     */
    val kind: Kind
        get() = when {
            hasLoginValue -> Kind.Login
            notes != null -> Kind.SecureNote
            invalidPasskeyCount > 0 -> Kind.UnusablePasskeys
            else -> Kind.Login
        }

    private val hasLoginValue: Boolean
        get() = password != null ||
            username != null ||
            uris.isNotEmpty() ||
            totp != null ||
            passkeys.isNotEmpty()

    /**
     * The entry with only the [imported] of its passkeys. The others count as
     * passkeys Keyguard cannot use, as if they had not read.
     */
    fun withImportedPasskeys(
        imported: List<PassPasskey>,
    ): ParsedPassEntry = copy(
        passkeys = imported,
        invalidPasskeyCount = invalidPasskeyCount + passkeys.size - imported.size,
    )

    enum class Kind {
        /** A login, which may hold nothing but its title. */
        Login,
        SecureNote,

        /** Nothing but passkeys Keyguard cannot use; it is skipped and they are counted. */
        UnusablePasskeys,
    }
}
