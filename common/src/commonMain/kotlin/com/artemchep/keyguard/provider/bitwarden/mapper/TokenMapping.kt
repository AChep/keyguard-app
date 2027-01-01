package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildHost
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildSendUrl
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildWebVaultUrl
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_private_vault
import com.artemchep.keyguard.res.account_shared_vault
import org.jetbrains.compose.resources.StringResource

/**
 * @param nativeHost the host a native account of the given type shows,
 * see [labelRes].
 */
inline fun ServiceToken.toDomain(
    nativeHost: (NativeAccountToken.Type) -> String,
): DAccount = when (this) {
    is BitwardenToken -> toDomain()
    is KeePassToken -> toDomain()
    is NativeAccountToken -> toDomain(host = nativeHost(type))
}

fun BitwardenToken.toDomain(): DAccount {
    val environment = env.back()
    return DAccount(
        id = AccountId(id),
        username = user.email,
        host = environment.buildHost(),
        webVaultUrl = environment.buildWebVaultUrl(),
        localVaultUrl = null,
        type = AccountType.BITWARDEN,
        sendBaseUrl = environment.buildSendUrl(),
    )
}

fun KeePassToken.toDomain(): DAccount {
    val host = getHostName()
    return DAccount(
        id = AccountId(id),
        username = null,
        host = host,
        webVaultUrl = null,
        localVaultUrl = (database.location as? FileLocation.Local)?.uri,
        type = AccountType.KEEPASS,
    )
}

/**
 * @param host what the account shows in place of a server: the
 * name of its type, see [labelRes].
 */
fun NativeAccountToken.toDomain(
    host: String,
): DAccount = DAccount(
    id = AccountId(id),
    username = null,
    host = host,
    webVaultUrl = null,
    localVaultUrl = null,
    type = AccountType.NATIVE,
)

/**
 * The name of a native account's type. A native account shows it in
 * place of a host, and the "add account" lists offer each type by it.
 */
val NativeAccountToken.Type.labelRes: StringResource
    get() = when (this) {
        NativeAccountToken.Type.Private -> Res.string.account_private_vault
        NativeAccountToken.Type.Shareable -> Res.string.account_shared_vault
    }

fun KeePassToken.getHostName(): String = kotlin.run {
    // Focus on the dedicated file name
    // property if it is available.
    if (database.fileName.isNotEmpty()) {
        return@run database.fileName
    }

    database.location.displayName
}
