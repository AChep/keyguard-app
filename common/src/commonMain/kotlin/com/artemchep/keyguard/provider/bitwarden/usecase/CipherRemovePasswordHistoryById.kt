package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.usecase.CipherRemovePasswordHistoryById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.passwordHistory
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyCipherById
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherPart
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherParts

/**
 * @author Artem Chepurnyi
 */
class CipherRemovePasswordHistoryByIdImpl(
    private val modifyCipherById: ModifyCipherById,
) : CipherRemovePasswordHistoryById {
    companion object {
        private const val TAG = "CipherRemovePasswordHistoryById.bitwarden"
    }

    override fun invoke(
        cipherId: String,
        passwordIds: List<String>,
    ): IO<Unit> = remove(cipherId, passwordIds, reads = emptyMap())

    // The user picked from a list: it gives the revision the list was read from.
    override fun withRead(
        cipherId: String,
        passwordIds: List<String>,
        revision: Long,
    ): IO<Unit> = remove(cipherId, passwordIds, reads = mapOf(cipherId to revision))

    private fun remove(
        cipherId: String,
        passwordIds: List<String>,
        reads: Map<String, Long>,
    ): IO<Unit> = modifyCipherById(
        setOf(cipherId),
        // The elements left keep their ids: only the chosen ones are taken out.
        parts = CipherParts.Of(CipherPart.PasswordHistory),
        reads = reads,
    ) { model ->
        var new = model
        new = new.copy(
            data_ = BitwardenCipher.passwordHistory
                .modify(new.data_) { oldPasswordHistory ->
                    oldPasswordHistory
                        .filter { it.id !in passwordIds }
                },
        )
        new
    }.map { Unit }
}
