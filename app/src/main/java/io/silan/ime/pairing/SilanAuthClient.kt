package io.silan.ime.pairing

import android.content.Context
import android.os.Build
import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretStore
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Client presentation metadata sent on `/oauth/token` bootstrap exchange. */
data class SilanClientMetadata(
    val label: String,
    val deviceType: String,
    val os: String,
) {
    companion object {
        fun fromAndroidContext(context: Context): SilanClientMetadata {
            val model = Build.MODEL?.trim().orEmpty()
            val label = if (model.isNotEmpty()) "Silan 输入法 · $model" else "Silan 输入法"
            val isTablet = context.resources.configuration.smallestScreenWidthDp >= 600
            val deviceType = if (isTablet) "tablet" else "mobile"
            val release = Build.VERSION.RELEASE?.trim().orEmpty()
            val os = if (release.isNotEmpty()) "Android $release" else "Android"
            return SilanClientMetadata(label = label, deviceType = deviceType, os = os)
        }
    }
}

/** Response shape for `GET /api/ime/health` (Silan Task 2). */
data class SilanImeHealth(
    val environmentId: String,
    val environmentName: String,
    val serverVersion: String,
    val modelConfigured: Boolean,
    val memoryAvailable: Boolean,
    val serverAsrAvailable: Boolean,
    val grantedScopes: Set<String>,
    val latencyMs: Long,
)

/**
 * Abstraction over Silan Task 2 IME endpoints (`/api/ime/health`, `/api/ime/disconnect`) so paths
 * or response shapes can be adjusted cleanly without touching pairing/token management logic.
 */
interface SilanImeEndpoints {
    val healthPath: String
    val disconnectPath: String
    fun parseHealthResponse(jsonBody: String, latencyMs: Long): SilanImeHealth?
}

object DefaultSilanImeEndpoints : SilanImeEndpoints {
    override val healthPath: String = "/api/ime/health"
    override val disconnectPath: String = "/api/ime/disconnect"

    override fun parseHealthResponse(jsonBody: String, latencyMs: Long): SilanImeHealth? {
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val environmentId = (obj["environmentId"] as? String)?.trim().orEmpty()
        val environmentName = (obj["environmentName"] as? String)?.trim().orEmpty()
        val serverVersion = (obj["serverVersion"] as? String)?.trim().orEmpty()
        val modelConfigured = obj["modelConfigured"] as? Boolean ?: false
        val memoryAvailable = obj["memoryAvailable"] as? Boolean ?: false
        val serverAsrAvailable = obj["serverAsrAvailable"] as? Boolean ?: false
        val scopes = (obj["grantedScopes"] as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.toSet()
            ?: emptySet()
        if (environmentId.isEmpty() && environmentName.isEmpty() && serverVersion.isEmpty()) {
            return null
        }
        return SilanImeHealth(
            environmentId = environmentId,
            environmentName = environmentName,
            serverVersion = serverVersion,
            modelConfigured = modelConfigured,
            memoryAvailable = memoryAvailable,
            serverAsrAvailable = serverAsrAvailable,
            grantedScopes = scopes,
            latencyMs = latencyMs,
        )
    }
}

data class SilanPairOutcome(
    val serverBaseUrl: String,
    val environmentName: String,
    val grantedScopes: Set<String>,
    val expiresAtMs: Long,
    val health: SilanImeHealth?,
)

data class SilanHttpResponse(
    val code: Int,
    val body: String,
    val latencyMs: Long,
)

data class SilanDisconnectOutcome(
    val remoteRevoked: Boolean,
    val localCleared: Boolean,
)

sealed class SilanAuthError(val userMessage: String) {
    data object NotPaired : SilanAuthError("尚未连接到 Silan")
    data class Revoked(val dpopFailureReason: String? = null) : SilanAuthError(
        if (dpopFailureReason == "time_window") {
            "设备时间与服务端偏差过大，请检查系统时间后重新配对"
        } else {
            "连接已被 Silan 撤销或超过 30 天未续期，已清除本地凭证，请重新扫码配对"
        },
    )

    data object PairingCredentialInvalid : SilanAuthError("配对码已过期或已被使用，请在 Silan 重新生成二维码")
    data object ScopeNotGranted :
        SilanAuthError("此配对链接缺少输入法权限，请在 Silan 选择「Silan 输入法」预设重新生成")

    data object CleartextBlocked :
        SilanAuthError("公网地址必须使用 HTTPS，局域网明文连接仅支持私有地址")

    data object KeystoreFailed : SilanAuthError("本机密钥库写入失败，请重试")
    data class EndpointUnavailable(val httpCode: Int) :
        SilanAuthError(
            if (httpCode == 404) {
                "服务端尚未启用输入法接口（HTTP 404），请升级 Silan 服务端"
            } else {
                "Silan 服务端暂时不可用（HTTP $httpCode）"
            },
        )

    data class ServerError(val httpCode: Int) : SilanAuthError("连接失败（HTTP $httpCode）")
    data class Network(val detail: String) : SilanAuthError("无法连接到你的 Silan：$detail")
    data class Protocol(val detail: String) : SilanAuthError("服务端返回异常响应：$detail")
}

sealed class SilanAuthResult<out T> {
    data class Success<T>(val value: T) : SilanAuthResult<T>()
    data class Failure(val error: SilanAuthError) : SilanAuthResult<Nothing>()
}

/**
 * Manages Silan OAuth 2.0 Token Exchange (RFC 8693) + DPoP (RFC 9449) pairing, single-flight
 * 30-day rolling token renewal, 401 revocation handling, health probes, and disconnect.
 *
 * Never logs access tokens, one-time pairing codes, or private keys.
 */
class SilanAuthClient internal constructor(
    private val secretStore: SecretStore,
    private val prefs: SilanPairingPrefs,
    private val dpopSigner: DpopSigner,
    private val httpClient: OkHttpClient,
    private val clientMetadata: SilanClientMetadata,
    private val endpoints: SilanImeEndpoints = DefaultSilanImeEndpoints,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val renewalSkewMs: Long = DEFAULT_RENEWAL_SKEW_MS,
) {
    private val renewalLock = Any()

    /**
     * Exchanges a one-time pairing credential for a hardware-bound `dpop-access-token` at
     * `POST /oauth/token`, persists credentials, and runs a best-effort health probe.
     */
    fun pair(
        target: SilanPairingTarget,
        requestedScopes: List<String>? = DEFAULT_IME_SCOPES,
    ): SilanAuthResult<SilanPairOutcome> {
        val baseUrl = target.serverBaseUrl.trim().trimEnd('/')
        if (!SilanNetworkPolicy.isCleartextAllowedUrl(baseUrl)) {
            return SilanAuthResult.Failure(SilanAuthError.CleartextBlocked)
        }
        val tokenUrl = "$baseUrl$OAUTH_TOKEN_PATH"
        val proof = try {
            dpopSigner.createProof(method = "POST", url = tokenUrl)
        } catch (_: Exception) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }

        val form = FormBody.Builder()
            .add("grant_type", TOKEN_EXCHANGE_GRANT_TYPE)
            .add("subject_token", target.oneTimeToken)
            .add("subject_token_type", BOOTSTRAP_TOKEN_TYPE)
            .add("requested_token_type", ACCESS_TOKEN_TYPE)
            .apply {
                val scopeValue = requestedScopes?.filter { it.isNotBlank() }?.joinToString(" ")
                if (!scopeValue.isNullOrBlank()) {
                    add("scope", scopeValue)
                }
                if (clientMetadata.label.isNotBlank()) add("client_label", clientMetadata.label)
                if (clientMetadata.deviceType.isNotBlank()) add("client_device_type", clientMetadata.deviceType)
                if (clientMetadata.os.isNotBlank()) add("client_os", clientMetadata.os)
            }
            .build()

        val request = Request.Builder()
            .url(tokenUrl)
            .header("DPoP", proof)
            .header("Accept", "application/json")
            .post(form)
            .build()

        val httpResp = executeRaw(httpClient, request)
        val resp = when (httpResp) {
            is SilanAuthResult.Failure -> return httpResp
            is SilanAuthResult.Success -> httpResp.value
        }

        if (resp.code == 401) {
            return SilanAuthResult.Failure(SilanAuthError.PairingCredentialInvalid)
        }
        if (resp.code == 400) {
            val reason = parseErrorField(resp.body, "reason")
            return if (reason == "invalid_scope" || reason == "scope_not_granted") {
                SilanAuthResult.Failure(SilanAuthError.ScopeNotGranted)
            } else {
                SilanAuthResult.Failure(SilanAuthError.ServerError(resp.code))
            }
        }
        if (resp.code == 502 || resp.code == 503 || resp.code == 504) {
            return SilanAuthResult.Failure(SilanAuthError.EndpointUnavailable(resp.code))
        }
        if (resp.code !in 200..299) {
            return SilanAuthResult.Failure(SilanAuthError.ServerError(resp.code))
        }

        val tokenPayload = parseAccessTokenResponse(resp.body)
            ?: return SilanAuthResult.Failure(SilanAuthError.Protocol("令牌响应缺少必要字段"))
        if (!tokenPayload.tokenType.equals("DPoP", ignoreCase = true)) {
            return SilanAuthResult.Failure(SilanAuthError.Protocol("服务端未签发 DPoP 绑定令牌"))
        }

        val written = secretStore.writeSilanAccessToken(tokenPayload.accessToken)
        if (!written) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }

        val now = clockMs()
        val expiresAtMs = now + tokenPayload.expiresInSeconds * 1_000L
        val fallbackName = target.label?.takeIf { it.isNotBlank() }
            ?: baseUrl.toHttpUrlOrNull()?.host
            ?: baseUrl

        prefs.savePairedSession(
            serverBaseUrl = baseUrl,
            environmentId = "",
            environmentName = fallbackName,
            grantedScopes = tokenPayload.scopes,
            tokenExpiresAtMs = expiresAtMs,
        )

        // Best-effort health probe to fetch environmentName/id & initial latency.
        // If Silan Task 2 isn't deployed yet (404), keep the successful pairing intact.
        val health = when (val probe = checkHealth()) {
            is SilanAuthResult.Success -> probe.value
            is SilanAuthResult.Failure -> null
        }

        val resolvedName = health?.environmentName?.takeIf { it.isNotBlank() } ?: fallbackName
        val resolvedScopes = health?.grantedScopes?.takeIf { it.isNotEmpty() } ?: tokenPayload.scopes
        return SilanAuthResult.Success(
            SilanPairOutcome(
                serverBaseUrl = baseUrl,
                environmentName = resolvedName,
                grantedScopes = resolvedScopes,
                expiresAtMs = expiresAtMs,
                health = health,
            ),
        )
    }

    /**
     * Returns a valid DPoP access token, renewing transparently via a single-flight lock when
     * within [renewalSkewMs] of expiry or when [forceRefreshRejectedToken] matches the stored token.
     */
    fun getValidAccessToken(forceRefreshRejectedToken: String? = null): SilanAuthResult<String> {
        val fastRecord = prefs.load()
        if (fastRecord.status == SilanPairingStatus.REVOKED) {
            return SilanAuthResult.Failure(SilanAuthError.Revoked())
        }
        if (!fastRecord.isPaired) {
            return SilanAuthResult.Failure(SilanAuthError.NotPaired)
        }
        val fastToken = secretStore.readSilanAccessToken()
        if (!fastToken.isNullOrBlank() &&
            fastToken != forceRefreshRejectedToken &&
            fastRecord.tokenExpiresAtMs - clockMs() > renewalSkewMs
        ) {
            return SilanAuthResult.Success(fastToken)
        }

        return synchronized(renewalLock) {
            val record = prefs.load()
            if (record.status == SilanPairingStatus.REVOKED) {
                return@synchronized SilanAuthResult.Failure(SilanAuthError.Revoked())
            }
            if (!record.isPaired) {
                return@synchronized SilanAuthResult.Failure(SilanAuthError.NotPaired)
            }
            val currentToken = secretStore.readSilanAccessToken()
            if (currentToken.isNullOrBlank()) {
                prefs.markRevoked()
                return@synchronized SilanAuthResult.Failure(SilanAuthError.Revoked())
            }
            if (currentToken != forceRefreshRejectedToken &&
                record.tokenExpiresAtMs - clockMs() > renewalSkewMs
            ) {
                return@synchronized SilanAuthResult.Success(currentToken)
            }
            renewTokenLocked(record.serverBaseUrl, currentToken)
        }
    }

    private fun renewTokenLocked(
        serverBaseUrl: String,
        currentToken: String,
    ): SilanAuthResult<String> {
        if (!SilanNetworkPolicy.isCleartextAllowedUrl(serverBaseUrl)) {
            return SilanAuthResult.Failure(SilanAuthError.CleartextBlocked)
        }
        val tokenUrl = "${serverBaseUrl.trimEnd('/')}$OAUTH_TOKEN_PATH"
        val proof = try {
            dpopSigner.createProof(method = "POST", url = tokenUrl)
        } catch (_: Exception) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }

        // Renewal must NOT include `scope` (Silan rejects `scope` on access_token renewal).
        val form = FormBody.Builder()
            .add("grant_type", TOKEN_EXCHANGE_GRANT_TYPE)
            .add("subject_token", currentToken)
            .add("subject_token_type", ACCESS_TOKEN_TYPE)
            .add("requested_token_type", ACCESS_TOKEN_TYPE)
            .build()

        val request = Request.Builder()
            .url(tokenUrl)
            .header("DPoP", proof)
            .header("Accept", "application/json")
            .post(form)
            .build()

        val httpResp = executeRaw(httpClient, request)
        val resp = when (httpResp) {
            is SilanAuthResult.Failure -> return httpResp
            is SilanAuthResult.Success -> httpResp.value
        }

        if (resp.code == 401) {
            val dpopReason = parseErrorField(resp.body, "dpopFailureReason")
            clearTokenAndMarkRevoked()
            return SilanAuthResult.Failure(SilanAuthError.Revoked(dpopReason))
        }
        if (resp.code == 502 || resp.code == 503 || resp.code == 504) {
            return SilanAuthResult.Failure(SilanAuthError.EndpointUnavailable(resp.code))
        }
        if (resp.code !in 200..299) {
            return SilanAuthResult.Failure(SilanAuthError.ServerError(resp.code))
        }

        val parsed = parseAccessTokenResponse(resp.body)
            ?: return SilanAuthResult.Failure(SilanAuthError.Protocol("续期响应格式无效"))
        if (!parsed.tokenType.equals("DPoP", ignoreCase = true)) {
            return SilanAuthResult.Failure(SilanAuthError.Protocol("续期令牌类型无效"))
        }

        if (!secretStore.writeSilanAccessToken(parsed.accessToken)) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }
        val newExpiresAtMs = clockMs() + parsed.expiresInSeconds * 1_000L
        prefs.updateTokenMetadata(
            tokenExpiresAtMs = newExpiresAtMs,
            grantedScopes = parsed.scopes.takeIf { it.isNotEmpty() },
        )
        return SilanAuthResult.Success(parsed.accessToken)
    }

    internal fun resolveEndpointUrl(path: String): SilanAuthResult<String> {
        val record = prefs.load()
        if (record.status == SilanPairingStatus.REVOKED) {
            return SilanAuthResult.Failure(SilanAuthError.Revoked())
        }
        if (!record.isPaired) {
            return SilanAuthResult.Failure(SilanAuthError.NotPaired)
        }
        val baseUrl = record.serverBaseUrl.trimEnd('/')
        if (!SilanNetworkPolicy.isCleartextAllowedUrl(baseUrl)) {
            return SilanAuthResult.Failure(SilanAuthError.CleartextBlocked)
        }
        val normalizedPath = if (path.startsWith('/')) path else "/$path"
        return SilanAuthResult.Success("$baseUrl$normalizedPath")
    }

    internal fun buildDpopRequest(
        method: String,
        fullUrl: String,
        accessToken: String,
        body: RequestBody?,
        extraHeaders: Map<String, String> = emptyMap(),
        defaultAccept: String = "application/json",
    ): SilanAuthResult<Request> {
        val proof = try {
            dpopSigner.createProof(method = method, url = fullUrl, accessToken = accessToken)
        } catch (_: Exception) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }
        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("Authorization", "DPoP $accessToken")
            .header("DPoP", proof)
            .header("Accept", defaultAccept)
        for ((k, v) in extraHeaders) {
            reqBuilder.header(k, v)
        }
        val effectiveBody = if (body == null && method.equals("POST", ignoreCase = true)) {
            ByteArray(0).toRequestBody(null)
        } else {
            body
        }
        reqBuilder.method(method.uppercase(), effectiveBody)
        return SilanAuthResult.Success(reqBuilder.build())
    }

    internal fun revokeAfterUnauthorized(responseBody: String): SilanAuthError.Revoked {
        val dpopReason = parseErrorField(responseBody, "dpopFailureReason")
        clearTokenAndMarkRevoked()
        return SilanAuthError.Revoked(dpopReason)
    }

    internal fun isIncludeAppNameInSync(): Boolean = prefs.isIncludeAppNameInSync()

    internal fun parseHealthResponse(jsonBody: String, latencyMs: Long): SilanImeHealth? =
        endpoints.parseHealthResponse(jsonBody, latencyMs)

    internal fun healthPath(): String = endpoints.healthPath

    internal fun recordHealthSuccess(health: SilanImeHealth) {
        prefs.updateHealthInfo(
            environmentId = health.environmentId,
            environmentName = health.environmentName,
            grantedScopes = health.grantedScopes,
            lastHealthyAtMs = clockMs(),
            lastLatencyMs = health.latencyMs,
        )
    }

    /**
     * Executes a DPoP-authenticated HTTP request against the paired Silan environment.
     * Transparently renews near-expiry tokens and retries once on HTTP 401 before revoking.
     */
    fun executeAuthenticated(
        method: String,
        path: String,
        body: RequestBody? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        clientOverride: OkHttpClient? = null,
    ): SilanAuthResult<SilanHttpResponse> {
        val fullUrl = when (val resolved = resolveEndpointUrl(path)) {
            is SilanAuthResult.Failure -> return resolved
            is SilanAuthResult.Success -> resolved.value
        }
        val client = clientOverride ?: httpClient

        val initialToken = when (val tokenRes = getValidAccessToken()) {
            is SilanAuthResult.Failure -> return tokenRes
            is SilanAuthResult.Success -> tokenRes.value
        }

        val firstAttempt = sendDpopRequest(client, method, fullUrl, initialToken, body, extraHeaders)
        val firstResp = when (firstAttempt) {
            is SilanAuthResult.Failure -> return firstAttempt
            is SilanAuthResult.Success -> firstAttempt.value
        }
        if (firstResp.code != 401) {
            return SilanAuthResult.Success(firstResp)
        }

        // Token may have just expired or been rotated on the server; attempt one single-flight renewal.
        val renewedToken = when (val renewRes = getValidAccessToken(forceRefreshRejectedToken = initialToken)) {
            is SilanAuthResult.Failure -> return renewRes
            is SilanAuthResult.Success -> renewRes.value
        }

        val retryAttempt = sendDpopRequest(client, method, fullUrl, renewedToken, body, extraHeaders)
        val retryResp = when (retryAttempt) {
            is SilanAuthResult.Failure -> return retryAttempt
            is SilanAuthResult.Success -> retryAttempt.value
        }
        if (retryResp.code == 401) {
            return SilanAuthResult.Failure(revokeAfterUnauthorized(retryResp.body))
        }
        return SilanAuthResult.Success(retryResp)
    }

    /** Probes `GET /api/ime/health` and updates stored environment info & latency. */
    fun checkHealth(): SilanAuthResult<SilanImeHealth> {
        val healthClient = httpClient.newBuilder()
            .connectTimeout(HEALTH_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HEALTH_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(HEALTH_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
        val resp = when (val res = executeAuthenticated("GET", endpoints.healthPath, clientOverride = healthClient)) {
            is SilanAuthResult.Failure -> return res
            is SilanAuthResult.Success -> res.value
        }
        if (resp.code == 404 || resp.code == 502 || resp.code == 503 || resp.code == 504) {
            return SilanAuthResult.Failure(SilanAuthError.EndpointUnavailable(resp.code))
        }
        if (resp.code == 403) {
            return SilanAuthResult.Failure(SilanAuthError.ScopeNotGranted)
        }
        if (resp.code !in 200..299) {
            return SilanAuthResult.Failure(SilanAuthError.ServerError(resp.code))
        }
        val parsed = endpoints.parseHealthResponse(resp.body, resp.latencyMs)
            ?: return SilanAuthResult.Failure(SilanAuthError.Protocol("健康检查响应格式无效"))
        prefs.updateHealthInfo(
            environmentId = parsed.environmentId,
            environmentName = parsed.environmentName,
            grantedScopes = parsed.grantedScopes,
            lastHealthyAtMs = clockMs(),
            lastLatencyMs = parsed.latencyMs,
        )
        return SilanAuthResult.Success(parsed)
    }

    /**
     * Best-effort notifies `POST /api/ime/disconnect`, then unconditionally clears the stored
     * access token, deletes the hardware DPoP key, and clears pairing preferences.
     */
    fun disconnect(): SilanDisconnectOutcome {
        val record = prefs.load()
        val token = secretStore.readSilanAccessToken()
        var remoteRevoked = false
        if (record.isPaired && !token.isNullOrBlank() && SilanNetworkPolicy.isCleartextAllowedUrl(record.serverBaseUrl)) {
            val baseUrl = record.serverBaseUrl.trimEnd('/')
            val path = if (endpoints.disconnectPath.startsWith('/')) endpoints.disconnectPath else "/${endpoints.disconnectPath}"
            val fullUrl = "$baseUrl$path"
            val shortClient = httpClient.newBuilder()
                .connectTimeout(DISCONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(DISCONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(DISCONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
            val emptyJson = "{}".toRequestBody(JSON_MEDIA_TYPE)
            val attempt = sendDpopRequest(shortClient, "POST", fullUrl, token, emptyJson, emptyMap())
            if (attempt is SilanAuthResult.Success && attempt.value.code in 200..299) {
                remoteRevoked = true
            }
        }
        synchronized(renewalLock) {
            secretStore.clearSilanAccessToken()
            runCatching { dpopSigner.deleteKey() }
            prefs.clearAll()
        }
        return SilanDisconnectOutcome(remoteRevoked = remoteRevoked, localCleared = true)
    }

    private fun clearTokenAndMarkRevoked() {
        secretStore.clearSilanAccessToken()
        prefs.markRevoked()
    }

    private fun sendDpopRequest(
        client: OkHttpClient,
        method: String,
        fullUrl: String,
        accessToken: String,
        body: RequestBody?,
        extraHeaders: Map<String, String>,
    ): SilanAuthResult<SilanHttpResponse> {
        val request = when (val built = buildDpopRequest(method, fullUrl, accessToken, body, extraHeaders)) {
            is SilanAuthResult.Failure -> return built
            is SilanAuthResult.Success -> built.value
        }
        return executeRaw(client, request)
    }

    private fun executeRaw(
        client: OkHttpClient,
        request: Request,
    ): SilanAuthResult<SilanHttpResponse> {
        val startNs = System.nanoTime()
        return try {
            client.newCall(request).execute().use { response ->
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                val body = response.body?.string().orEmpty()
                SilanAuthResult.Success(
                    SilanHttpResponse(
                        code = response.code,
                        body = body,
                        latencyMs = latencyMs,
                    ),
                )
            }
        } catch (_: CleartextPolicyViolationException) {
            SilanAuthResult.Failure(SilanAuthError.CleartextBlocked)
        } catch (_: SocketTimeoutException) {
            SilanAuthResult.Failure(SilanAuthError.Network("连接超时"))
        } catch (_: UnknownHostException) {
            SilanAuthResult.Failure(SilanAuthError.Network("无法解析服务器地址"))
        } catch (_: SSLException) {
            SilanAuthResult.Failure(SilanAuthError.Network("TLS 证书校验失败"))
        } catch (_: IOException) {
            SilanAuthResult.Failure(SilanAuthError.Network("网络不可达或服务端离线"))
        }
    }

    private data class ParsedTokenResponse(
        val accessToken: String,
        val tokenType: String,
        val expiresInSeconds: Long,
        val scopes: Set<String>,
    )

    private fun parseAccessTokenResponse(jsonBody: String): ParsedTokenResponse? {
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val accessToken = (obj["access_token"] as? String)?.trim().orEmpty()
        val tokenType = (obj["token_type"] as? String)?.trim().orEmpty()
        val expiresIn = (obj["expires_in"] as? Number)?.toLong() ?: 0L
        val scopeStr = (obj["scope"] as? String)?.trim().orEmpty()
        if (accessToken.isEmpty() || tokenType.isEmpty() || expiresIn <= 0L) return null
        val scopes = scopeStr.split(' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        return ParsedTokenResponse(
            accessToken = accessToken,
            tokenType = tokenType,
            expiresInSeconds = expiresIn,
            scopes = scopes,
        )
    }

    private fun parseErrorField(jsonBody: String, field: String): String? {
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        return (obj[field] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private class CleartextPolicyViolationException : IOException("Cleartext HTTP is not allowed for public hosts")

    companion object {
        const val SCOPE_IME_ASSIST = "ime:assist"
        const val SCOPE_IME_MEMORY_WRITE = "ime:memory:write"
        const val SCOPE_IME_VOICE_TRANSCRIBE = "ime:voice:transcribe"

        val DEFAULT_IME_SCOPES: List<String> = listOf(
            SCOPE_IME_ASSIST,
            SCOPE_IME_MEMORY_WRITE,
            SCOPE_IME_VOICE_TRANSCRIBE,
        )

        const val OAUTH_TOKEN_PATH = "/oauth/token"
        const val TOKEN_EXCHANGE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:token-exchange"
        const val BOOTSTRAP_TOKEN_TYPE = "urn:t3:params:oauth:token-type:environment-bootstrap"
        const val ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"
        const val DEFAULT_RENEWAL_SKEW_MS = 5L * 60L * 1_000L

        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val READ_TIMEOUT_MS = 10_000L
        private const val CALL_TIMEOUT_MS = 12_000L
        private const val HEALTH_CONNECT_TIMEOUT_MS = 2_500L
        private const val HEALTH_READ_TIMEOUT_MS = 2_500L
        private const val HEALTH_CALL_TIMEOUT_MS = 4_000L
        private const val DISCONNECT_TIMEOUT_MS = 2_500L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(cleartextGuardInterceptor())
            .build()

        internal fun cleartextGuardInterceptor(): Interceptor = Interceptor { chain ->
            val req = chain.request()
            if (!req.url.isHttps && !SilanNetworkPolicy.isCleartextAllowedHost(req.url.host)) {
                throw CleartextPolicyViolationException()
            }
            chain.proceed(req)
        }

        fun create(
            context: Context,
            endpoints: SilanImeEndpoints = DefaultSilanImeEndpoints,
        ): SilanAuthClient = SilanAuthClient(
            secretStore = SecretStore.create(context),
            prefs = SilanPairingPrefs.create(context),
            dpopSigner = DpopSigner.createAndroid(),
            httpClient = defaultHttpClient(),
            clientMetadata = SilanClientMetadata.fromAndroidContext(context),
            endpoints = endpoints,
        )
    }
}
