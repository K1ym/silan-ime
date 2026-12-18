package io.silan.ime.pairing

import android.content.Context
import android.os.Build
import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretStore
import io.silan.ime.telemetry.OutboundCategory
import io.silan.ime.telemetry.OutboundTargetKind
import io.silan.ime.telemetry.TelemetryRuntime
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

/** Response shape for `GET /api/ime/health` (Silan v0.3 `ImeHealthResponseSchema`). */
data class SilanImeHealth(
    val ok: Boolean = true,
    val protocolVersion: String = "",
    val authorityEpoch: Long = 0L,
    val serverTimeMs: Long = 0L,
    val grantedScopes: Set<String> = emptySet(),
    val latencyMs: Long = 0L,
    val environmentId: String = "",
    val environmentName: String = "",
    val serverVersion: String = "",
    val modelConfigured: Boolean = true,
    val memoryAvailable: Boolean = true,
    val serverAsrAvailable: Boolean = false,
)

/**
 * Abstraction over Silan IME endpoints (`/api/ime/health`, `/api/ime/disconnect`) so paths
 * or response shapes remain cleanly isolated from pairing/token management logic.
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
        val okVal = obj["ok"] as? Boolean
        val protocolVersion = (obj["protocolVersion"] as? String)?.trim().orEmpty()
        val v03Scopes = extractStringSet(obj["scopes"] as? List<*>)
        val legacyScopes = extractStringSet(obj["grantedScopes"] as? List<*>)
        val scopes = if (v03Scopes.isNotEmpty()) v03Scopes else legacyScopes
        val authorityEpoch = (obj["authorityEpoch"] as? Number)?.toLong() ?: 0L
        val serverTimeMs = (obj["serverTimeMs"] as? Number)?.toLong()

        val environmentId = (obj["environmentId"] as? String)?.trim().orEmpty()
        val environmentName = (obj["environmentName"] as? String)?.trim().orEmpty()
        val serverVersion = (obj["serverVersion"] as? String)?.trim().orEmpty()

        // Primary Silan v0.3 contract: { ok, protocolVersion: "ime-m5", scopes, authorityEpoch, serverTimeMs }.
        if (okVal != null &&
            protocolVersion == SilanAuthClient.PROTOCOL_VERSION_M5 &&
            scopes.isNotEmpty() &&
            authorityEpoch >= 1L &&
            serverTimeMs != null &&
            serverTimeMs >= 0L
        ) {
            return SilanImeHealth(
                ok = okVal,
                protocolVersion = protocolVersion,
                authorityEpoch = authorityEpoch,
                serverTimeMs = serverTimeMs,
                grantedScopes = scopes,
                latencyMs = latencyMs,
                environmentId = environmentId,
                environmentName = environmentName,
                serverVersion = serverVersion,
                modelConfigured = (obj["modelConfigured"] as? Boolean) ?: okVal,
                memoryAvailable = (obj["memoryAvailable"] as? Boolean) ?: okVal,
                serverAsrAvailable = (obj["serverAsrAvailable"] as? Boolean)
                    ?: (SilanAuthClient.SCOPE_IME_VOICE_TRANSCRIBE in scopes),
            )
        }

        // Graceful fallback for legacy health shape when explicit environment metadata is present.
        if (environmentId.isNotEmpty() || environmentName.isNotEmpty() || serverVersion.isNotEmpty()) {
            return SilanImeHealth(
                ok = okVal ?: true,
                protocolVersion = protocolVersion,
                authorityEpoch = authorityEpoch.coerceAtLeast(0L),
                serverTimeMs = (serverTimeMs ?: 0L).coerceAtLeast(0L),
                grantedScopes = scopes,
                latencyMs = latencyMs,
                environmentId = environmentId,
                environmentName = environmentName,
                serverVersion = serverVersion,
                modelConfigured = obj["modelConfigured"] as? Boolean ?: false,
                memoryAvailable = obj["memoryAvailable"] as? Boolean ?: false,
                serverAsrAvailable = obj["serverAsrAvailable"] as? Boolean ?: false,
            )
        }

        return null
    }

    private fun extractStringSet(raw: List<*>?): Set<String> {
        if (raw == null || raw.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>(raw.size)
        for (item in raw) {
            val s = (item as? String)?.trim()
            if (!s.isNullOrEmpty()) out.add(s)
        }
        return out
    }
}

data class SilanPairOutcome(
    val serverBaseUrl: String,
    val environmentName: String,
    val grantedScopes: Set<String>,
    val expiresAtMs: Long,
    val health: SilanImeHealth?,
    val deviceId: String = "",
    val compartmentId: String = "",
    val authorityEpoch: Long = 0L,
    val renewalExpiresAtMs: Long = 0L,
)

data class SilanHttpResponse(
    val code: Int,
    val body: String,
    val latencyMs: Long,
)

data class SilanDisconnectOutcome(
    val remoteRevoked: Boolean,
    val localCleared: Boolean,
    val revokedEpoch: Long? = null,
    val shredded: Boolean = false,
)

sealed class SilanAuthError(val userMessage: String) {
    data object NotPaired : SilanAuthError("尚未连接到 Silan")
    data class Revoked(val dpopFailureReason: String? = null) : SilanAuthError(
        if (dpopFailureReason == "time_window" || dpopFailureReason == "dpop_iat_out_of_window") {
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
 * Manages Silan v0.3 RFC 9449 DPoP pairing (`POST /oauth/token`), single-flight 30-day rolling
 * `refresh_token` renewal, 401 revocation handling, health probes, and disconnect.
 *
 * Never logs access tokens, refresh tokens, one-time pairing codes, or private keys.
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
     * Exchanges a one-time pairing token for a hardware-bound DPoP access/refresh token pair at
     * `POST /oauth/token`, persists credentials, and runs a best-effort health probe.
     */
    fun pair(
        target: SilanPairingTarget,
        requestedScopes: List<String>? = DEFAULT_IME_SCOPES,
        deviceLabelOverride: String? = null,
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
            .add("grant_type", PAIRING_TOKEN_GRANT_TYPE)
            .add("pairing_token", target.oneTimeToken)
            .apply {
                val scopeValue = requestedScopes?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString(" ")
                if (!scopeValue.isNullOrBlank()) {
                    add("scope", scopeValue)
                }
                val rawLabel = deviceLabelOverride ?: clientMetadata.label
                val deviceLabel = rawLabel.trim().take(MAX_DEVICE_LABEL_CHARS)
                if (deviceLabel.isNotEmpty()) {
                    add("device_label", deviceLabel)
                }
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
            val dpopReason = parseErrorField(resp.body, "dpopFailureReason")
                ?: parseErrorField(resp.body, "error")
            if (dpopReason == "time_window" || dpopReason == "dpop_iat_out_of_window") {
                return SilanAuthResult.Failure(SilanAuthError.Revoked(dpopReason))
            }
            return SilanAuthResult.Failure(SilanAuthError.PairingCredentialInvalid)
        }
        if (resp.code == 403) {
            return SilanAuthResult.Failure(SilanAuthError.ScopeNotGranted)
        }
        if (resp.code == 400) {
            val reason = parseErrorField(resp.body, "reason") ?: parseErrorField(resp.body, "error")
            return if (reason == "invalid_scope" ||
                reason == "scope_not_granted" ||
                reason == "ime_scope_ceiling_exceeded"
            ) {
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

        if (!secretStore.writeSilanAccessToken(tokenPayload.accessToken)) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }
        if (tokenPayload.refreshToken.isNotEmpty()) {
            if (!secretStore.writeSilanRefreshToken(tokenPayload.refreshToken)) {
                secretStore.clearSilanAccessToken()
                return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
            }
        } else {
            secretStore.clearSilanRefreshToken()
        }

        val now = clockMs()
        val expiresAtMs = resolveAccessExpiresAtMs(now, tokenPayload)
        val fallbackName = target.label?.takeIf { it.isNotBlank() }
            ?: baseUrl.toHttpUrlOrNull()?.host
            ?: baseUrl

        prefs.savePairedSession(
            serverBaseUrl = baseUrl,
            environmentId = "",
            environmentName = fallbackName,
            grantedScopes = tokenPayload.scopes,
            tokenExpiresAtMs = expiresAtMs,
            deviceId = tokenPayload.deviceId,
            compartmentId = tokenPayload.compartmentId,
            authorityEpoch = tokenPayload.authorityEpoch,
            renewalExpiresAtMs = tokenPayload.renewalExpiresAtMs,
            jkt = tokenPayload.jkt,
            allowedSpaceIds = tokenPayload.allowedSpaceIds,
        )

        // Best-effort health probe to verify reachability, scopes, and initial latency.
        // If health isn't available yet (404), keep the successful pairing intact.
        val health = when (val probe = checkHealth()) {
            is SilanAuthResult.Success -> probe.value
            is SilanAuthResult.Failure -> null
        }

        val resolvedName = health?.environmentName?.takeIf { it.isNotBlank() } ?: fallbackName
        val resolvedScopes = health?.grantedScopes?.takeIf { it.isNotEmpty() } ?: tokenPayload.scopes
        val resolvedEpoch = health?.authorityEpoch?.takeIf { it >= 1L } ?: tokenPayload.authorityEpoch
        return SilanAuthResult.Success(
            SilanPairOutcome(
                serverBaseUrl = baseUrl,
                environmentName = resolvedName,
                grantedScopes = resolvedScopes,
                expiresAtMs = expiresAtMs,
                health = health,
                deviceId = tokenPayload.deviceId,
                compartmentId = tokenPayload.compartmentId,
                authorityEpoch = resolvedEpoch,
                renewalExpiresAtMs = tokenPayload.renewalExpiresAtMs,
            ),
        )
    }

    /**
     * Returns a valid DPoP access token, renewing transparently via a single-flight lock using
     * `grant_type=refresh_token` when within [renewalSkewMs] of expiry or when
     * [forceRefreshRejectedToken] matches the stored token.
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
            if (!currentToken.isNullOrBlank() &&
                currentToken != forceRefreshRejectedToken &&
                record.tokenExpiresAtMs - clockMs() > renewalSkewMs
            ) {
                return@synchronized SilanAuthResult.Success(currentToken)
            }
            val refreshToken = secretStore.readSilanRefreshToken()
            if (refreshToken.isNullOrBlank()) {
                clearTokenAndMarkRevoked()
                return@synchronized SilanAuthResult.Failure(SilanAuthError.Revoked())
            }
            renewTokenLocked(record.serverBaseUrl, refreshToken)
        }
    }

    private fun renewTokenLocked(
        serverBaseUrl: String,
        refreshToken: String,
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

        val form = FormBody.Builder()
            .add("grant_type", REFRESH_TOKEN_GRANT_TYPE)
            .add("refresh_token", refreshToken)
            .build()

        val request = Request.Builder()
            .url(tokenUrl)
            .header("DPoP", proof)
            .header("Accept", "application/json")
            .post(form)
            .build()

        val httpResp = executeRaw(httpClient, request)
        val resp = when (httpResp) {
            is SilanAuthResult.Failure -> {
                TelemetryRuntime.storeIfInitialized()?.recordAuthRefresh(succeeded = false)
                TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                    target = OutboundTargetKind.SILAN_PAIRED,
                    category = OutboundCategory.AUTH,
                    payloadUnits = 1,
                    latencyMs = 0L,
                    httpStatus = null,
                    succeeded = false,
                )
                return httpResp
            }
            is SilanAuthResult.Success -> httpResp.value
        }

        if (resp.code == 401) {
            TelemetryRuntime.storeIfInitialized()?.recordAuthRefresh(succeeded = false)
            TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                target = OutboundTargetKind.SILAN_PAIRED,
                category = OutboundCategory.AUTH,
                payloadUnits = 1,
                latencyMs = resp.latencyMs,
                httpStatus = resp.code,
                succeeded = false,
            )
            val dpopReason = parseErrorField(resp.body, "dpopFailureReason")
                ?: parseErrorField(resp.body, "error")
            clearTokenAndMarkRevoked()
            return SilanAuthResult.Failure(SilanAuthError.Revoked(dpopReason))
        }
        if (resp.code == 502 || resp.code == 503 || resp.code == 504) {
            TelemetryRuntime.storeIfInitialized()?.recordAuthRefresh(succeeded = false)
            return SilanAuthResult.Failure(SilanAuthError.EndpointUnavailable(resp.code))
        }
        if (resp.code !in 200..299) {
            TelemetryRuntime.storeIfInitialized()?.recordAuthRefresh(succeeded = false)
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
        if (parsed.refreshToken.isNotEmpty() && !secretStore.writeSilanRefreshToken(parsed.refreshToken)) {
            return SilanAuthResult.Failure(SilanAuthError.KeystoreFailed)
        }
        val newExpiresAtMs = resolveAccessExpiresAtMs(clockMs(), parsed)
        prefs.updateTokenMetadata(
            tokenExpiresAtMs = newExpiresAtMs,
            grantedScopes = parsed.scopes.takeIf { it.isNotEmpty() },
            deviceId = parsed.deviceId.takeIf { it.isNotEmpty() },
            compartmentId = parsed.compartmentId.takeIf { it.isNotEmpty() },
            authorityEpoch = parsed.authorityEpoch.takeIf { it >= 1L },
            renewalExpiresAtMs = parsed.renewalExpiresAtMs.takeIf { it > 0L },
            jkt = parsed.jkt.takeIf { it.isNotEmpty() },
            allowedSpaceIds = parsed.allowedSpaceIds.takeIf { it.isNotEmpty() },
        )
        TelemetryRuntime.storeIfInitialized()?.recordAuthRefresh(succeeded = true)
        TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
            target = OutboundTargetKind.SILAN_PAIRED,
            category = OutboundCategory.AUTH,
            payloadUnits = 1,
            latencyMs = resp.latencyMs,
            httpStatus = resp.code,
            succeeded = true,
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
            ?: parseErrorField(responseBody, "error")
        clearTokenAndMarkRevoked()
        return SilanAuthError.Revoked(dpopReason)
    }

    internal fun isIncludeAppNameInSync(): Boolean = prefs.isIncludeAppNameInSync()

    internal fun selectedSpaceId(): String? = prefs.selectedSpaceId()

    fun hasVoiceTranscribeScope(): Boolean {
        val record = prefs.load()
        if (!record.isPaired) return false
        return record.grantedScopes.isEmpty() || SCOPE_IME_VOICE_TRANSCRIBE in record.grantedScopes
    }

    internal fun environmentName(): String = prefs.load().environmentName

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
            authorityEpoch = health.authorityEpoch,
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

    /** Probes `GET /api/ime/health` and updates stored scope, authority epoch & latency. */
    fun checkHealth(): SilanAuthResult<SilanImeHealth> {
        val healthClient = httpClient.newBuilder()
            .connectTimeout(HEALTH_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HEALTH_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(HEALTH_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
        val resp = when (val res = executeAuthenticated("GET", endpoints.healthPath, clientOverride = healthClient)) {
            is SilanAuthResult.Failure -> {
                TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                    target = OutboundTargetKind.SILAN_PAIRED,
                    category = OutboundCategory.HEALTH,
                    payloadUnits = 1,
                    latencyMs = 0L,
                    httpStatus = null,
                    succeeded = false,
                )
                return res
            }
            is SilanAuthResult.Success -> res.value
        }
        TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
            target = OutboundTargetKind.SILAN_PAIRED,
            category = OutboundCategory.HEALTH,
            payloadUnits = 1,
            latencyMs = resp.latencyMs,
            httpStatus = resp.code,
            succeeded = resp.code in 200..299,
        )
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
        if (!parsed.ok) {
            return SilanAuthResult.Failure(SilanAuthError.Protocol("服务端健康状态异常"))
        }
        recordHealthSuccess(parsed)
        return SilanAuthResult.Success(parsed)
    }

    /**
     * Best-effort notifies `POST /api/ime/disconnect` with `{ "deviceId", "shredCompartment" }`
     * (transparently renewing an expired access token via the 30-day refresh token first if needed),
     * then unconditionally clears stored access/refresh tokens, deletes the hardware DPoP key,
     * and clears pairing preferences.
     */
    fun disconnect(shredCompartment: Boolean = false): SilanDisconnectOutcome {
        val record = prefs.load()
        val deviceId = record.deviceId.trim()
        var remoteRevoked = false
        var revokedEpoch: Long? = null
        var shredded = false
        if (record.isPaired &&
            deviceId.isNotEmpty() &&
            SilanNetworkPolicy.isCleartextAllowedUrl(record.serverBaseUrl)
        ) {
            val shortClient = httpClient.newBuilder()
                .connectTimeout(DISCONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(DISCONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(DISCONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
            val payloadJson = buildDisconnectRequestJson(
                deviceId = deviceId,
                shredCompartment = shredCompartment,
            )
            val body = payloadJson.toRequestBody(JSON_MEDIA_TYPE)
            val attempt = executeAuthenticated(
                method = "POST",
                path = endpoints.disconnectPath,
                body = body,
                clientOverride = shortClient,
            )
            val httpStatus = (attempt as? SilanAuthResult.Success)?.value?.code
            val latencyMs = (attempt as? SilanAuthResult.Success)?.value?.latencyMs ?: 0L
            if (attempt is SilanAuthResult.Success && attempt.value.code in 200..299) {
                val obj = AiJson.parseObjectOrNull(attempt.value.body)
                remoteRevoked = (obj?.get("disconnected") as? Boolean)
                    ?: (obj?.get("revoked") as? Boolean)
                    ?: true
                revokedEpoch = (obj?.get("revokedEpoch") as? Number)?.toLong()?.takeIf { it >= 1L }
                shredded = (obj?.get("shredded") as? Boolean) ?: false
            }
            TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                target = OutboundTargetKind.SILAN_PAIRED,
                category = OutboundCategory.DISCONNECT,
                payloadUnits = payloadJson.length,
                latencyMs = latencyMs,
                httpStatus = httpStatus,
                succeeded = remoteRevoked,
            )
        }
        synchronized(renewalLock) {
            secretStore.clearSilanAccessToken()
            secretStore.clearSilanRefreshToken()
            runCatching { dpopSigner.deleteKey() }
            prefs.clearAll()
        }
        return SilanDisconnectOutcome(
            remoteRevoked = remoteRevoked,
            localCleared = true,
            revokedEpoch = revokedEpoch,
            shredded = shredded,
        )
    }

    private fun clearTokenAndMarkRevoked() {
        secretStore.clearSilanAccessToken()
        secretStore.clearSilanRefreshToken()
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
        val refreshToken: String,
        val tokenType: String,
        val expiresInSeconds: Long,
        val accessExpiresAtMs: Long,
        val renewalExpiresAtMs: Long,
        val scopes: Set<String>,
        val deviceId: String,
        val compartmentId: String,
        val authorityEpoch: Long,
        val jkt: String,
        val allowedSpaceIds: Set<String> = emptySet(),
    )

    private fun resolveAccessExpiresAtMs(nowMs: Long, parsed: ParsedTokenResponse): Long =
        if (parsed.expiresInSeconds > 0L) {
            nowMs + parsed.expiresInSeconds * 1_000L
        } else {
            parsed.accessExpiresAtMs
        }

    private fun parseAccessTokenResponse(jsonBody: String): ParsedTokenResponse? {
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val accessToken = ((obj["accessToken"] ?: obj["access_token"]) as? String)?.trim().orEmpty()
        val refreshToken = ((obj["refreshToken"] ?: obj["refresh_token"]) as? String)?.trim().orEmpty()
        val tokenType = ((obj["tokenType"] ?: obj["token_type"]) as? String)?.trim().orEmpty()
        val expiresIn = ((obj["expiresInSec"] ?: obj["expires_in"]) as? Number)?.toLong() ?: 0L
        val accessExpiresAtMs = (obj["accessExpiresAtMs"] as? Number)?.toLong()?.takeIf { it > 0L } ?: 0L
        val renewalExpiresAtMs = (obj["renewalExpiresAtMs"] as? Number)?.toLong()?.takeIf { it > 0L } ?: 0L

        if (accessToken.isEmpty() || tokenType.isEmpty() || (expiresIn <= 0L && accessExpiresAtMs <= 0L)) {
            return null
        }

        val scopesFromArray = (obj["scopes"] as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.toSet()
            .orEmpty()
        val scopeStr = (obj["scope"] as? String)?.trim().orEmpty()
        val scopesFromString = if (scopeStr.isNotEmpty()) {
            scopeStr.split(WHITESPACE_REGEX)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        } else {
            emptySet()
        }
        val scopes = if (scopesFromArray.isNotEmpty()) scopesFromArray else scopesFromString

        val deviceId = (obj["deviceId"] as? String)?.trim().orEmpty()
        val compartmentId = (obj["compartmentId"] as? String)?.trim().orEmpty()
        val authorityEpoch = (obj["authorityEpoch"] as? Number)?.toLong()?.takeIf { it >= 1L } ?: 0L
        val jkt = (obj["jkt"] as? String)?.trim().orEmpty()
        val allowedSpaceIds = (obj["allowedSpaceIds"] as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.toSet()
            .orEmpty()

        return ParsedTokenResponse(
            accessToken = accessToken,
            refreshToken = refreshToken,
            tokenType = tokenType,
            expiresInSeconds = expiresIn,
            accessExpiresAtMs = accessExpiresAtMs,
            renewalExpiresAtMs = renewalExpiresAtMs,
            scopes = scopes,
            deviceId = deviceId,
            compartmentId = compartmentId,
            authorityEpoch = authorityEpoch,
            jkt = jkt,
            allowedSpaceIds = allowedSpaceIds,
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
        const val PAIRING_TOKEN_GRANT_TYPE = "urn:silan:params:oauth:grant-type:pairing-token"
        const val REFRESH_TOKEN_GRANT_TYPE = "refresh_token"
        const val PROTOCOL_VERSION_M5 = "ime-m5"
        const val DEFAULT_RENEWAL_SKEW_MS = 5L * 60L * 1_000L

        private const val MAX_DEVICE_LABEL_CHARS = 128
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val READ_TIMEOUT_MS = 10_000L
        private const val CALL_TIMEOUT_MS = 12_000L
        private const val HEALTH_CONNECT_TIMEOUT_MS = 2_500L
        private const val HEALTH_READ_TIMEOUT_MS = 2_500L
        private const val HEALTH_CALL_TIMEOUT_MS = 4_000L
        private const val DISCONNECT_TIMEOUT_MS = 2_500L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun buildDisconnectRequestJson(
            deviceId: String,
            shredCompartment: Boolean,
        ): String =
            """{"deviceId":${AiJson.quote(deviceId.trim())},"shredCompartment":$shredCompartment}"""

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
