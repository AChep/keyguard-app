package com.artemchep.keyguard.provider.bitwarden.usecase

import arrow.optics.dsl.notNull
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.usecase.ChangeCipherTotpById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.login
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherPart
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherParts
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyCipherById

class ChangeCipherTotpByIdImpl(
    private val modifyCipherById: ModifyCipherById,
) : ChangeCipherTotpById {
    override fun invoke(
        requests: Map<String, ChangeCipherTotpById.Request>,
    ): IO<Set<String>> = ioEffect {
        // Includes the logins that already held the requested value:
        // those are not written, but they hold it all the same.
        val applied = mutableSetOf<String>()
        modifyCipherById(
            requests.keys,
            parts = CipherParts.Of(CipherPart.LoginTotp),
        ) { model ->
            val request = requests.getValue(model.cipherId)
            // Same rule as the domain mapping: a blank value is no value.
            val currentTotp = model.data_.login?.totp
                ?.takeIf { it.isNotBlank() }
            if (currentTotp != request.expectedTotp) {
                // Changed since the request was made: leave it as is.
                return@modifyCipherById model
            }
            applied += model.cipherId
            val data = BitwardenCipher.login.notNull.modify(model.data_) { login ->
                login.copy(totp = request.totp)
            }
            model.copy(data_ = data)
        }.bind()
        applied.toSet()
    }
}
