package com.artemchep.keyguard.common.service.imports

/**
 * Every file format Keyguard can import. Declaration order is user-visible:
 * it is the order the import screen lists the formats in.
 */
enum class ImportFormatId {
    Chromium,
    Firefox,
    Safari,
    OnePassword,
    Bitwarden,
    Dashlane,
    Enpass,
    KeePass,
    Keeper,
    KeyguardZip,
    LastPass,
    NordPass,
    Pass,
    ProtonPass,
}

/**
 * A file format an [Importer] reads, as the import screen presents it.
 */
data class ImportFormat(
    val id: ImportFormatId,
    /**
     * The product name, shown verbatim; brand names are not translated.
     */
    val title: String,
    /**
     * Other products that export the very same file, e.g. Edge for the
     * Chromium format.
     */
    val aliases: List<String> = emptyList(),
    /**
     * The file extensions of an export, without the dot. Display-only: the
     * file picker accepts any file, because the platforms do not agree on a
     * MIME type for CSV, and the content is validated instead.
     */
    val extensions: List<String>,
    /**
     * Whether the file is decrypted with the vault's private OpenPGP keys,
     * which the import then reads before it opens the file. No other
     * format gets them.
     */
    val decryptsWithGpgKeys: Boolean = false,
    /**
     * Whether a key file unlocks the file, along with or instead of its
     * password. The password prompt then offers to pick one.
     */
    val unlocksWithKeyFile: Boolean = false,
)
