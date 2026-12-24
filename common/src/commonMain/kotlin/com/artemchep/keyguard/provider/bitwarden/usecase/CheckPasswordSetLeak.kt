package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.watchtower.PasswordPwnedDisabledException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.flatMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.model.CheckPasswordSetLeakRequest
import com.artemchep.keyguard.common.model.PasswordPwnage
import com.artemchep.keyguard.common.model.isSkippedPinCode
import com.artemchep.keyguard.common.service.hibp.passwords.PasswordPwnageRepository
import com.artemchep.keyguard.common.usecase.CheckPasswordSetLeak
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import com.artemchep.keyguard.common.usecase.GetCheckPwnedPasswords
import kotlinx.coroutines.flow.first

/**
 * @author Artem Chepurnyi
 */
class CheckPasswordSetLeakImpl(
    private val passwordPwnageRepository: PasswordPwnageRepository,
    private val getCheckPwnedPasswords: GetCheckPwnedPasswords,
    private val getCheckPinPasswords: GetCheckPinPasswords,
) : CheckPasswordSetLeak {
    override fun invoke(
        request: CheckPasswordSetLeakRequest,
    ): IO<Map<String, PasswordPwnage?>> = getCheckPwnedPasswords()
        .toIO()
        .flatMap { canCheckPwnedPassword ->
            if (!canCheckPwnedPassword) {
                val e = PasswordPwnedDisabledException()
                return@flatMap ioRaise(e)
            }

            performCheckPwnedPasswords(
                request = request,
            )
        }

    private fun performCheckPwnedPasswords(
        request: CheckPasswordSetLeakRequest,
    ): IO<Map<String, PasswordPwnage?>> = ioEffect {
        val checkPinPasswords = getCheckPinPasswords()
            .first()
        // PINs the user does not want checked are never sent out.
        val passwords = request.passwords
            .filterNotTo(mutableSetOf()) { it.isSkippedPinCode(checkPinPasswords) }
        passwordPwnageRepository
            .checkMany(
                passwords = passwords,
                cache = request.cache,
            )
            .bind()
    }
}
