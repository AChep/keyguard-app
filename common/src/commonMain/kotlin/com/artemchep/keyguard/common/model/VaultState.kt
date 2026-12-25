package com.artemchep.keyguard.common.model

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.vault.VaultSession
import com.artemchep.keyguard.platform.LeBiometricCipher
import kotlin.time.Instant

sealed interface VaultState {
    class Create(
        val createWithMasterPassword: WithPassword,
        val createWithMasterPasswordAndBiometric: WithBiometric?,
    ) : VaultState {
        class WithPassword(
            /**
             * Creates the vault with the password and the key derivation
             * of the master key.
             */
            val getCreateIo: (password: String, kdf: MasterKdf.Argon2id) -> IO<Unit>,
        )

        class WithBiometric(
            val getCipher: suspend () -> Either<Throwable, LeBiometricCipher>,
            /**
             * Creates the vault with the password and the key derivation
             * of the master key.
             */
            val getCreateIo: (password: String, kdf: MasterKdf.Argon2id) -> IO<Unit>,
            val requireConfirmation: Boolean,
        )
    }

    class Unlock(
        val unlockWithMasterPassword: WithPassword,
        val unlockWithBiometric: WithBiometric?,
        val unlockWithYubiKey: WithYubiKey?,
        val lockInfo: LockInfo?,
        val unlockWithFido2: WithFido2? = null,
        val autoPrompt: AutoPrompt = AutoPrompt.Biometric,
    ) : VaultState {
        class WithPassword(
            /**
             * The key derivation the password goes through. Lets a
             * constrained host refuse it before it runs.
             */
            val kdf: MasterKdf,
            val getCreateIo: (String) -> IO<Unit>,
        )

        class WithBiometric(
            val getCipher: suspend () -> Either<Throwable, LeBiometricCipher>,
            val getCreateIo: () -> IO<Unit>,
            /**
             * Handles a failed biometric prompt. The returned IO
             * always fails with the given exception, after any
             * clean-up the failure requires.
             */
            val getFailureIo: (BiometricAuthException) -> IO<Unit>,
            val requireConfirmation: Boolean,
        )

        class WithYubiKey(
            val slot: Int,
            val challenge: ByteArray,
            val getCreateIo: (ByteArray) -> IO<Unit>,
        )

        sealed interface AutoPrompt {
            data object None : AutoPrompt
            data object Biometric : AutoPrompt

            class SecurityKey(
                val method: AutoUnlockMethod,
                val biometricFallback: Boolean,
                val isConnected: suspend () -> Boolean,
            ) : AutoPrompt
        }

        class WithFido2(
            val getRequest: () -> com.artemchep.keyguard.util.fido2.Fido2Operation.Derive,
            val getCreateIo: (ByteArray) -> IO<Unit>,
        )

        data class LockInfo(
            val type: LockReason,
            val timestamp: Instant,
            val reason: String,
        )
    }

    class Main(
        val masterKey: MasterKey,
        val changePassword: ChangePassword,
        val session: VaultSession,
    ) : VaultState {
        /**
         * Changes the master password or the key derivation of the vault.
         *
         * The getters take the current password and the [Change] to apply.
         */
        class ChangePassword(
            private val key: Any,
            /**
             * The current key derivation, from the same fingerprint as
             * the getters. A change of it always changes the [key] too.
             */
            val kdf: MasterKdf,
            val withMasterPassword: WithPassword,
        ) {
            sealed interface Change {
                /**
                 * A new app password. Keeps the current [kdf]: an [MasterKdf.Argon2id]
                 * stays as is, any other derivation moves to [MasterKdf.Argon2id.DEFAULT].
                 */
                data class Password(
                    val newPassword: String,
                ) : Change

                /** A new key derivation. Keeps the app password. */
                data class Kdf(
                    val kdf: MasterKdf.Argon2id,
                ) : Change
            }

            class WithPassword(
                val getCreateIo: (
                    currentPassword: String,
                    change: Change,
                ) -> IO<Report>,
            )

            /**
             * What a completed password change did not carry over.
             *
             * @property authoritiesNotResealed the number of linked device groups whose
             *   authority key of this device the new password does not open: this device
             *   can no longer add or remove devices there.
             * @property nativeAccountsNotRewrapped the number of native accounts whose
             *   signing key or waiting recovery code needs repair.
             */
            data class Report(
                val authoritiesNotResealed: Int = 0,
                val nativeAccountsNotRewrapped: Int = 0,
                val nativeCleanupPending: Boolean = false,
            )

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (this::class != other?.let { it::class }) return false

                other as ChangePassword

                if (key != other.key) return false

                return true
            }

            override fun hashCode(): Int {
                return key.hashCode()
            }
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (this::class != other?.let { it::class }) return false

            other as Main

            if (session.id != other.session.id) return false
            if (masterKey != other.masterKey) return false
            if (changePassword != other.changePassword) return false

            return true
        }

        override fun hashCode(): Int {
            var result = session.id.hashCode()
            result = 31 * result + masterKey.hashCode()
            result = 31 * result + changePassword.hashCode()
            return result
        }
    }

    data object Loading : VaultState
}
