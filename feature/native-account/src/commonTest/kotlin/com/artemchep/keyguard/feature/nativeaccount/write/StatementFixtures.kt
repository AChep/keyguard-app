package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType

/**
 * A new private account named [name], of the caller's [secrets], signed by [person], made of
 * the person's seed, and [device], made of the device's (`PSign` by its two keys): the
 * `genesis`, with the hash of the name record and the kit's commitment; the name record, with
 * 16 random bytes of salt; the recovery box, signed by the person; the device's `deviceAdd`,
 * signed by the device and then the person. The public keys are worked out from the secrets
 * through the caller's cryptography.
 */
internal fun StatementWriter.newPrivateAccount(
    name: String,
    secrets: NewAccountSecrets,
    person: PersonSigningKey,
    device: PersonSigningKey,
): Signed<NewAccount> = newAccount(AccountType.Private, name, secrets, person, device)
