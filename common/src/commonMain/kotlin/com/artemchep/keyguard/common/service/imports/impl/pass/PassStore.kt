package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.service.imports.ImportInput
import com.artemchep.keyguard.common.service.imports.impl.readUnencryptedArchive

private const val GPG_SUFFIX = ".gpg"
private const val AGE_SUFFIX = ".age"
private const val GPG_ID_NAME = ".gpg-id"
private const val GPG_ID_COMMENT = '#'

/** The folder macOS adds to an archive it makes, beside the folder the user picked. */
private const val MACOS_METADATA_PREFIX = "__MACOSX/"

/** Bounds the recipients an error message lists. */
private const val MAX_RECIPIENTS = 5

/**
 * A pass or gopass store, as read from a ZIP of its folder.
 */
internal class PassStore(
    /** The encrypted entries, in archive order. */
    val entries: List<Entry>,
    /**
     * The keys the store is encrypted for, from its `.gpg-id` files, the
     * store's own first; deduplicated and capped.
     */
    val recipients: List<String>,
) {
    sealed interface Entry {
        /** The folders and the file name without its extension, below the store root. */
        val path: List<String>

        /** An entry encrypted with OpenPGP. */
        class Gpg(
            override val path: List<String>,
            val bytes: ByteArray,
        ) : Entry

        /** An entry encrypted with age, which Keyguard does not decrypt. */
        class Age(
            override val path: List<String>,
        ) : Entry
    }
}

/**
 * Reads a ZIP of a store. Entries are the files whose name ends in `.gpg`
 * or `.age`. A folder that wraps the whole store is not part of the paths:
 * one that every entry shares, and that is hidden (`.password-store`) or
 * holds a `.gpg-id` itself (gopass `root`). Below it, every path with a
 * hidden segment is ignored (`.git`, `.gopass`, `.public-keys`, …), as is
 * every other file.
 */
internal fun ImportInput.readPassStore(): PassStore {
    val archive = readUnencryptedArchive(::keepsBytes)
    val names = archive.names.filterNot { it.startsWith(MACOS_METADATA_PREFIX) }
    val wrapper = wrapperFolderOrNull(names)
    val entries = mutableListOf<PassStore.Entry>()
    val gpgIds = mutableListOf<Pair<List<String>, ByteArray>>()
    names.forEach { name ->
        val segments = name
            .removePrefix(wrapper?.let { "$it/" }.orEmpty())
            .split('/')
            .filter { it.isNotEmpty() }
        val folders = segments.dropLast(1)
        if (segments.isEmpty() || folders.any(::isHidden)) {
            return@forEach
        }
        val base = segments.last()
        // An entry's path, without its `.gpg` or `.age` extension.
        val path = folders + base.substringBeforeLast('.')
        when {
            base == GPG_ID_NAME -> archive.entries[name]
                ?.let { gpgIds += segments to it }

            isHidden(base) -> Unit

            base.endsWith(GPG_SUFFIX, ignoreCase = true) -> archive.entries[name]
                ?.let { bytes ->
                    entries += PassStore.Entry.Gpg(
                        path = path,
                        bytes = bytes,
                    )
                }

            base.endsWith(AGE_SUFFIX, ignoreCase = true) -> entries += PassStore.Entry.Age(
                path = path,
            )
        }
    }
    return PassStore(
        entries = entries,
        recipients = recipients(gpgIds),
    )
}

/**
 * Whether the bytes of the archive file [name] are kept: those of an entry
 * or a `.gpg-id` that is not ignored. The folder that wraps the store is not
 * known yet, so a hidden top folder is kept here and checked later.
 */
private fun keepsBytes(
    name: String,
): Boolean {
    if (name.startsWith(MACOS_METADATA_PREFIX)) {
        return false
    }
    val segments = name.split('/')
    val base = segments.last()
    val isFile = base == GPG_ID_NAME ||
        (base.endsWith(GPG_SUFFIX, ignoreCase = true) && !isHidden(base))
    return isFile && segments.drop(1).dropLast(1).none(::isHidden)
}

/**
 * The top folder that every entry shares, if it wraps a store rather
 * than being a folder of one.
 */
private fun wrapperFolderOrNull(
    names: List<String>,
): String? {
    val top = names
        .map { it.substringBefore('/', missingDelimiterValue = "") }
        .distinct()
        .singleOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    return top.takeIf { isHidden(it) || "$top/$GPG_ID_NAME" in names }
}

/**
 * The lines of the `.gpg-id` files, outermost file first, without
 * comments and blank lines.
 */
private fun recipients(
    gpgIds: List<Pair<List<String>, ByteArray>>,
): List<String> = gpgIds
    .sortedWith(compareBy({ it.first.size }, { it.first.joinToString("/") }))
    .asSequence()
    .flatMap { (_, bytes) -> bytes.decodeToString().lineSequence() }
    .map { it.substringBefore(GPG_ID_COMMENT).trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .take(MAX_RECIPIENTS)
    .toList()

private fun isHidden(
    segment: String,
): Boolean = segment.startsWith('.')
