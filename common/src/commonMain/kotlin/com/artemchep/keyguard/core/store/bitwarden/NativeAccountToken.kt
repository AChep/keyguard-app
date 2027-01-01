package com.artemchep.keyguard.core.store.bitwarden

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Represents a native account: its items are written on the
 * device and synced device to device.
 *
 * Everything in it is stored inside the vault database, which
 * is encrypted under the vault's key. The ids are hex, the keys
 * are base64.
 */
@Serializable
@SerialName("native")
data class NativeAccountToken(
    /** The local id of the account, not the protocol's id. */
    override val id: String = Uuid.random().toString(),
    /** The protocol's id of the account: the id of its `genesis`, 64 lower-case hex characters. */
    val account: String,
    val type: Type,
    /** This device's person, by id. */
    val person: String,
    /**
     * This device, by the id of its `deviceAdd`, or `null` if the vault
     * was put back where the device's keys are not.
     */
    val device: String? = null,
    /** Minimum reader level for locally retained signed objects. An unmarked store cannot be opened. */
    val format: ULong? = null,
    /** The person's sealing secret, 32 bytes. */
    val sealingSecret: String,
    /** The person's signing seed, wrapped. */
    val signingSeed: WrappedSecret,
    /** The code of a recovery kit that waits to be saved or discarded, wrapped. */
    val kitCode: WrappedSecret? = null,
    /** When the person confirmed saving this device's recovery kit, or `null` without confirmation. */
    val kitSavedAt: Instant? = null,
    /** The device's own keys, `null` together with the [device]. */
    val deviceKeys: DeviceKeys? = null,
    /**
     * The relay the account's devices meet through, as linked devices name theirs: its
     * address, or `null` for the relay Keyguard hosts. A pairing code carries it to a new
     * device.
     */
    val relayUrl: String? = null,
    /** The address of the relay's ICE servers, or `null` for the relay's own. */
    val iceUrl: String? = null,
    /** This device's bearer token for the relay. Never included in a pairing code or sent to peers. */
    val relayAccessToken: String? = null,
    /**
     * `true` to let the relay keep encrypted changes for this account's devices that are
     * offline, its mailbox. Off, this device leaves nothing
     * there and fetches nothing: changes go only while two devices are online together. Chosen
     * when the account is made, as linked devices choose theirs, and carried by a pairing code
     * to each device added later. Each device may change its own.
     */
    val relayStorage: Boolean = true,
    /** The attachment download rule of this device only. */
    val attachmentDownloads: NativeAttachmentDownloads = NativeAttachmentDownloads.Default,
    /** Local state, never sent to a peer. */
    val repair: Set<Secret> = emptySet(),
    val approvalId: String? = null,
    /** Present only while the vault password change awaits resolution. */
    val pendingRewrap: PendingRewrap? = null,
    /** Invitation and recovery commit locally first. A recorded peer contact confirms enrolment. */
    val installedBeforePeer: Boolean = false,
    /** Local names for first-sync guidance before the invited vault has a synced profile. */
    val invitation: Invitation? = null,
) : ServiceToken {
    @Serializable
    data class Invitation(
        val deviceName: String,
        val vaultName: String,
    )

    /** The fresh vault salts identify the two fingerprints without storing a password verifier. */
    @Serializable
    data class PendingRewrap(
        val oldSalt: String,
        val newSalt: String,
        val signingSeed: WrappedSecret,
        val kitCode: WrappedSecret?,
        val repair: Set<Secret> = emptySet(),
    ) {
        override fun toString(): String = "PendingRewrap([redacted])"
    }

    @Serializable
    enum class Secret { SigningSeed, RecoveryCode }

    @Serializable
    enum class Type {
        Private,
        Shareable,
    }

    /**
     * A secret that only the app password opens. The key is derived
     * with Argon2id from the app password and the [salt].
     */
    @Serializable
    data class WrappedSecret(
        /** 16 random bytes, made for this wrapping. */
        val salt: String,
        val memoryKib: Int,
        val passes: Int,
        val lanes: Int,
        /** The wrapped secret. */
        val wrapped: String,
        /**
         * 32 random bytes as the platform's hardware key store encrypted
         * them, or `null` where the platform has no such store.
         */
        val hardwareKey: String? = null,
    ) {
        override fun toString(): String = "WrappedSecret(" +
            "memoryKib=$memoryKib, " +
            "passes=$passes, " +
            "lanes=$lanes, " +
            "hardwareKey=${hardwareKey != null}" +
            ")"
    }

    /** Where the device's own keys are kept. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @JsonClassDiscriminator(DB_TYPE_CLASS_DISCRIMINATOR)
    sealed interface DeviceKeys {
        /** The keys are in the vault database itself. */
        @Serializable
        @SerialName("in_vault")
        data class InVault(
            /** The device's signing seed, 32 bytes. */
            val signingSeed: String,
            /**
             * The secret the device's session keys come from, 32 bytes: its
             * X25519 key and its ML-KEM-1024 key are derived from it the way
             * a person's sealing keys are derived from the sealing secret.
             */
            val sessionSecret: String,
        ) : DeviceKeys {
            override fun toString(): String = "InVault([redacted])"
        }
    }

    override fun toString(): String = "NativeAccountToken(" +
        "id=$id, " +
        "account=$account, " +
        "type=$type, " +
        "person=$person, " +
        "device=$device, " +
        "format=$format, " +
        "signingSeed=$signingSeed, " +
        "kitCode=$kitCode, " +
        "kitSavedAt=$kitSavedAt, " +
        "deviceKeys=$deviceKeys, " +
        "relayUrl=$relayUrl, " +
        "iceUrl=$iceUrl" +
        ")"
}

/** Maximum plaintext size for automatic peer downloads, independent of offline pins. */
@Serializable
@Suppress("MagicNumber") // The size choices shown on the Sync screen, in MiB.
enum class NativeAttachmentDownloads(val maxMiB: Int) {
    OnDemand(0),
    UpTo1MiB(1),
    UpTo4MiB(4),
    UpTo16MiB(16),
    UpTo32MiB(32),
    All(100),
    ;

    val maxBytes: Long get() = maxMiB * 1024L * 1024L

    companion object {
        val Default = UpTo4MiB
    }
}
