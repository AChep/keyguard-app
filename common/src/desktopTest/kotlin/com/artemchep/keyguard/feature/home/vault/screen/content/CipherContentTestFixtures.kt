package com.artemchep.keyguard.feature.home.vault.screen.content

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.app.parser.AndroidAppFDroidParser
import com.artemchep.keyguard.common.service.app.parser.AndroidAppGooglePlayParser
import com.artemchep.keyguard.common.service.app.parser.IosAppAppStoreParser
import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.GetJustDeleteMeByUrl
import com.artemchep.keyguard.common.usecase.GetJustGetMyDataByUrl
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactoryDefault
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import java.lang.reflect.Proxy

/**
 * The services of the content rows of an item, for tests: the services that
 * read an item work, the ones that reach out of it fail.
 */
internal fun testCipherContentServices() = CipherContentServices(
    cryptoGenerator = NativeCryptoGenerator(),
    dateFormatter = FixedDateFormatter,
    getTotpCode = object : GetTotpCode {
        override fun invoke(token: TotpToken): Flow<Either<Throwable, TotpCode>> =
            flowOf(Either.Left(UnsupportedOperationException()))
    },
    getPasswordStrength = object : GetPasswordStrength {
        override fun invoke(password: String): IO<PasswordStrength> =
            ioRaise(UnsupportedOperationException())
    },
    getGravatarUrl = unusedService(),
    keyPairGenerator = unusedService(),
    sshCertificateParser = unusedService(),
    gpgPublicKeyParser = GpgPublicKeyParserUnsupported,
    cipherUnsecureUrlCheck = object : CipherUnsecureUrlCheck {
        override fun invoke(url: String): Boolean = false
    },
    cipherUnsecureUrlAutoFix = unusedService(),
    cipherFieldSwitchToggle = unusedService(),
    getJustDeleteMeByUrl = object : GetJustDeleteMeByUrl {
        override fun invoke(url: String): IO<JustDeleteMeServiceInfo?> = io(null)
    },
    getJustGetMyDataByUrl = object : GetJustGetMyDataByUrl {
        override fun invoke(url: String): IO<JustGetMyDataServiceInfo?> = io(null)
    },
    iosAppAppStoreParser = IosAppAppStoreParser(unusedHttpClient, Json),
    androidAppGooglePlayParser = AndroidAppGooglePlayParser(unusedHttpClient, Json),
    androidAppFDroidParser = AndroidAppFDroidParser(unusedHttpClient),
    executeCommand = unusedService(),
    vaultViewRouteFactory = VaultViewRouteFactoryDefault,
    vaultRouteFactory = VaultRouteFactoryDefault,
    placeholderFactories = emptyList(),
)

/** The app stores are asked only about the apps of an item, which the tests have none of. */
private val unusedHttpClient = HttpClient(MockEngine { error("The test makes no requests") })

/** A service that the code under test never calls. */
internal inline fun <reified T : Any> unusedService(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { proxy, method, args ->
    when (method.name) {
        "toString" -> "unused ${T::class.simpleName}"
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.firstOrNull()
        else -> error("${T::class.simpleName}.${method.name} is not used by this test")
    }
} as T
