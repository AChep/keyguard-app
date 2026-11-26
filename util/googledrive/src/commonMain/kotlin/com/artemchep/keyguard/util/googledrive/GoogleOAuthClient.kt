package com.artemchep.keyguard.util.googledrive

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

object GoogleOAuth {
    const val AUTHORIZATION_URL = "https://accounts.google.com/o/oauth2/v2/auth"
    const val TOKEN_URL = "https://oauth2.googleapis.com/token"
}

class GoogleOAuthTokens(
    val accessToken: String,
    /** How long the access token stays valid, if the server said. */
    val expiresIn: Duration?,
    /** Null when the server did not issue one, as on a refresh. */
    val refreshToken: String?,
    val scopes: Set<String>,
) {
    override fun toString(): String = "GoogleOAuthTokens(" +
        "expiresIn=$expiresIn, " +
        "refreshToken=${if (refreshToken == null) null else "<redacted>"}, " +
        "scopes=$scopes)"
}

/**
 * The token endpoint of Google's OAuth 2.0 for installed apps. A desktop
 * client has a client secret, which Google does not treat as confidential;
 * mobile clients have none.
 */
interface GoogleOAuthClient {
    /** Redeems an authorization code. A code can be redeemed only once. */
    suspend fun exchangeCode(
        clientId: String,
        clientSecret: String?,
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): GoogleOAuthTokens

    suspend fun refresh(
        clientId: String,
        clientSecret: String?,
        refreshToken: String,
    ): GoogleOAuthTokens
}

sealed class GoogleOAuthException(
    /** The `error` code of the response, such as `invalid_grant`. */
    val error: String?,
    val statusCode: Int?,
    val retryable: Boolean,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The code or the refresh token is invalid, expired or revoked. */
    class InvalidGrant(
        error: String?,
        statusCode: Int?,
    ) : GoogleOAuthException(
        error = error,
        statusCode = statusCode,
        retryable = false,
        message = "Google rejected the authorization grant ($error).",
    )

    /** The client is unknown, or not allowed to use this flow. */
    class InvalidClient(
        error: String?,
        statusCode: Int?,
    ) : GoogleOAuthException(
        error = error,
        statusCode = statusCode,
        retryable = false,
        message = "Google rejected the OAuth client ($error).",
    )

    class Transient(
        statusCode: Int? = null,
        cause: Throwable? = null,
    ) : GoogleOAuthException(
        error = null,
        statusCode = statusCode,
        retryable = true,
        message = "Google's token endpoint failed with a transient error" +
            (statusCode?.let { " (HTTP $it)" } ?: "") + ".",
        cause = cause,
    )

    class Protocol(
        detail: String,
        error: String? = null,
        statusCode: Int? = null,
        cause: Throwable? = null,
    ) : GoogleOAuthException(
        error = error,
        statusCode = statusCode,
        retryable = false,
        message = "Google's token endpoint returned an unexpected response: $detail.",
        cause = cause,
    )
}

/** A [GoogleOAuthClient] on an [httpClient] that does not follow redirects. */
class KtorGoogleOAuthClient(
    private val httpClient: HttpClient,
    private val tokenUrl: String = GoogleOAuth.TOKEN_URL,
    private val userAgent: String? = null,
) : GoogleOAuthClient {
    init {
        require(httpClient.pluginOrNull(HttpRedirect) == null) {
            "Google OAuth requests need an HTTP client that does not follow redirects."
        }
    }

    override suspend fun exchangeCode(
        clientId: String,
        clientSecret: String?,
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): GoogleOAuthTokens = requestTokens(
        Parameters.build {
            append("grant_type", "authorization_code")
            append("code", code)
            append("code_verifier", codeVerifier)
            append("redirect_uri", redirectUri)
            append("client_id", clientId)
            clientSecret?.let { append("client_secret", it) }
        },
    )

    override suspend fun refresh(
        clientId: String,
        clientSecret: String?,
        refreshToken: String,
    ): GoogleOAuthTokens = requestTokens(
        Parameters.build {
            append("grant_type", "refresh_token")
            append("refresh_token", refreshToken)
            append("client_id", clientId)
            clientSecret?.let { append("client_secret", it) }
        },
    )

    @Suppress("TooGenericExceptionCaught")
    private suspend fun requestTokens(
        form: Parameters,
    ): GoogleOAuthTokens = try {
        httpClient.prepareRequest(tokenUrl) {
            method = HttpMethod.Post
            expectSuccess = false
            userAgent?.let { header(HttpHeaders.UserAgent, it) }
            setBody(FormDataContent(form))
        }.execute { response ->
            val status = response.status.value
            val text = response.readTokenText()
            if (response.status.isSuccess()) {
                parseTokens(text, status)
            } else {
                throw tokenError(text, status)
            }
        }
    } catch (e: GoogleOAuthException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw GoogleOAuthException.Transient(cause = e)
    }

    private suspend fun HttpResponse.readTokenText(): String {
        val channel = bodyAsChannel()
        try {
            val bytes = channel.readBuffer(MAX_RESPONSE_BYTES + 1L).readByteArray()
            if (bytes.size > MAX_RESPONSE_BYTES) {
                throw GoogleOAuthException.Protocol("the response is too large", statusCode = status.value)
            }
            return bytes.decodeToString()
        } finally {
            if (!channel.isClosedForRead) {
                channel.cancel(CancellationException("Stopped reading a bounded OAuth response"))
            }
        }
    }

    @Suppress("ThrowsCount")
    private fun parseTokens(
        text: String,
        status: Int,
    ): GoogleOAuthTokens {
        val dto = try {
            OAuthJson.decodeFromString<TokenResponseDto>(text)
        } catch (e: SerializationException) {
            throw GoogleOAuthException.Protocol("invalid JSON", statusCode = status, cause = e)
        } catch (e: IllegalArgumentException) {
            throw GoogleOAuthException.Protocol("invalid JSON", statusCode = status, cause = e)
        }
        val accessToken = dto.accessToken?.takeIf { it.isNotEmpty() }
            ?: throw GoogleOAuthException.Protocol("no access token", statusCode = status)
        if (dto.tokenType != null && !dto.tokenType.equals("Bearer", ignoreCase = true)) {
            throw GoogleOAuthException.Protocol("unsupported token type", statusCode = status)
        }
        return GoogleOAuthTokens(
            accessToken = accessToken,
            expiresIn = dto.expiresIn?.takeIf { it > 0L }?.seconds,
            refreshToken = dto.refreshToken?.takeIf { it.isNotEmpty() },
            scopes = dto.scope
                ?.split(' ')
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                .orEmpty(),
        )
    }

    private fun tokenError(
        text: String,
        status: Int,
    ): GoogleOAuthException {
        val error = try {
            OAuthJson.decodeFromString<TokenErrorDto>(text).error
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return when {
            status == STATUS_TOO_MANY_REQUESTS || status >= STATUS_SERVER_ERROR ->
                GoogleOAuthException.Transient(statusCode = status)

            error == "invalid_grant" -> GoogleOAuthException.InvalidGrant(error, status)

            error == "invalid_client" || error == "unauthorized_client" ->
                GoogleOAuthException.InvalidClient(error, status)

            else -> GoogleOAuthException.Protocol("token request failed", error = error, statusCode = status)
        }
    }

    private companion object {
        private const val MAX_RESPONSE_BYTES = 64L * 1024L
        private const val STATUS_TOO_MANY_REQUESTS = 429
        private const val STATUS_SERVER_ERROR = 500
    }
}

private val OAuthJson = Json {
    ignoreUnknownKeys = true
}

@Serializable
private class TokenResponseDto(
    @SerialName("access_token")
    val accessToken: String? = null,
    @SerialName("expires_in")
    val expiresIn: Long? = null,
    @SerialName("refresh_token")
    val refreshToken: String? = null,
    @SerialName("scope")
    val scope: String? = null,
    @SerialName("token_type")
    val tokenType: String? = null,
)

@Serializable
private class TokenErrorDto(
    @SerialName("error")
    val error: String? = null,
)
