package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection

/** The only output retained after checking the copy. Cipher ids are in reference revision order. */
internal class NativeUpgradeRows(
    val collection: BitwardenCollection,
    val ciphers: List<String>,
) {
    companion object {
        // Avoid a second transaction for small collections. Cap the retained ids
        // at 2 MiB of encoded text, independently of available heap.
        val itemLimit = 512..16_384
        const val MAX_ID_BYTES = 128L
    }
}
