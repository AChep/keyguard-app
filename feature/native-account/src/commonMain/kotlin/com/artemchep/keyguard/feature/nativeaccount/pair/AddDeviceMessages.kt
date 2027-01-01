package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBool
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborItem
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborText
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.ID_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.cborIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id

// What both sides of flow 1 share.

/** The numbers of flow 1's messages. */
internal object AddDeviceMessages {
    const val FIRST = 1uL
    const val SECOND = 2uL
    const val THIRD = 3uL
}

/**
 * Flow 1's message 1: `[1, n, prev]`, or for [PairingPurpose.Join] `[1, n, prev, relay, ice,
 * storage]`. `relay` and `ice` are text of at most [NativePairingCode.MAX_URL_SIZE] bytes as
 * UTF-8, empty for the default one; `storage` is a boolean.
 *
 * @property n the `n` of the new device's `deviceAdd`.
 * @property prev its `prev`.
 * @property relay the account's relay settings, with [PairingPurpose.Join] only: with the other
 * purpose the new device has them from the code it read.
 */
internal class AddDeviceFirst(
    val n: ULong,
    val prev: List<Id>,
    val relay: PairingRelay?,
) {
    fun toMessage(): PairingMessage.Flow {
        val relayItems = relay?.run { listOf(CborText(url.orEmpty()), CborText(ice.orEmpty()), CborBool(storage)) }
        return PairingMessage.Flow(AddDeviceMessages.FIRST, listOf(CborUInt(n), cborIds(prev)) + relayItems.orEmpty())
    }

    companion object {
        private const val ACCOUNT_ITEMS = 2
        private const val RELAY_ITEMS = 3

        /** Message 1 of [items] in a pairing for [purpose], or null where they are not exactly its layout. */
        @Suppress("ReturnCount") // Each part of the layout stops it.
        fun read(
            items: List<CborItem>,
            purpose: PairingPurpose,
        ): AddDeviceFirst? {
            val withRelay = purpose == PairingPurpose.Join
            if (items.size != ACCOUNT_ITEMS + if (withRelay) RELAY_ITEMS else 0) return null
            val n = (items[0] as? CborUInt)?.value ?: return null
            val prev = (items[1] as? CborList)?.items?.map { item ->
                (item as? CborBytes)?.value?.takeIf { it.size == ID_SIZE }?.let(Id::of) ?: return null
            } ?: return null
            val relay = if (withRelay) relay(items.drop(ACCOUNT_ITEMS)) ?: return null else null
            return AddDeviceFirst(n, prev, relay)
        }

        @Suppress("ReturnCount") // Each item stops it.
        private fun relay(items: List<CborItem>): PairingRelay? {
            val (url, ice, storage) = items
            if (url !is CborText || !NativePairingCode.urlFits(url.value)) return null
            if (ice !is CborText || !NativePairingCode.urlFits(ice.value)) return null
            if (storage !is CborBool) return null
            return PairingRelay(
                url = url.value.takeIf { it.isNotEmpty() },
                ice = ice.value.takeIf { it.isNotEmpty() },
                storage = storage.value,
            )
        }
    }
}
