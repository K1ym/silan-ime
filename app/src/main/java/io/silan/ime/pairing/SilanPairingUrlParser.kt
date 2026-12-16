package io.silan.ime.pairing

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class SilanTransportKind(val displayName: String) {
    LAN("局域网"),
    TAILSCALE("Tailscale"),
    SILAN_CONNECT("Silan Connect"),
    HTTPS_CUSTOM("HTTPS"),
    ;

    companion object {
        fun classify(serverBaseUrl: String): SilanTransportKind {
            val url = serverBaseUrl.trim().toHttpUrlOrNull() ?: return HTTPS_CUSTOM
            val host = url.host.lowercase(Locale.US)
            if (host.endsWith(".ts.net") || SilanNetworkPolicy.isTailscaleIp(host)) {
                return TAILSCALE
            }
            if (!url.isHttps || SilanNetworkPolicy.isCleartextAllowedHost(host)) {
                return LAN
            }
            if (host.contains("connect.silan") ||
                host.endsWith(".silan.ai") ||
                host.endsWith(".silan.sh") ||
                host.endsWith(".trycloudflare.com")
            ) {
                return SILAN_CONNECT
            }
            return HTTPS_CUSTOM
        }
    }
}

/** Parsed Silan pairing target. [toString] redacts [oneTimeToken]. */
data class SilanPairingTarget(
    val serverBaseUrl: String,
    val oneTimeToken: String,
    val label: String? = null,
    val transportKind: SilanTransportKind = SilanTransportKind.classify(serverBaseUrl),
) {
    val isCleartext: Boolean
        get() = serverBaseUrl.startsWith("http://", ignoreCase = true)

    override fun toString(): String =
        "SilanPairingTarget(serverBaseUrl=$serverBaseUrl, label=$label, transportKind=$transportKind, hasToken=${oneTimeToken.isNotEmpty()})"
}

sealed class SilanPairingParseError(val userMessage: String) {
    data object EmptyInput : SilanPairingParseError("请扫描二维码或粘贴配对链接")
    data object InvalidUrl : SilanPairingParseError("配对链接格式不正确，请重新扫描或复制完整链接")
    data object UnsupportedProtocol : SilanPairingParseError("不支持的链接协议，请使用 Silan 生成的配对链接")
    data object MissingToken : SilanPairingParseError("配对链接中缺少配对码")
    data object MissingHost : SilanPairingParseError("请输入 Silan 服务器地址")
    data object MissingCode : SilanPairingParseError("请输入配对码")
    data object CleartextPublicHostNotAllowed :
        SilanPairingParseError("公网地址必须使用 HTTPS（仅局域网或本地地址允许 HTTP）")
}

sealed class SilanPairingParseResult {
    data class Success(val target: SilanPairingTarget) : SilanPairingParseResult()
    data class Failure(val error: SilanPairingParseError) : SilanPairingParseResult()
}

/** Enforces that cleartext `http://` is only permitted for loopback, LAN (RFC 1918 / .local), and tailnet ranges. */
object SilanNetworkPolicy {
    /** Cleartext is allowed app-wide (Android can't express CIDR ranges), so every client enforces it here. */
    val cleartextGuard: Interceptor = Interceptor { chain ->
        val req = chain.request()
        if (!req.url.isHttps && !isCleartextAllowedHost(req.url.host)) {
            throw IOException("Cleartext HTTP is not allowed for public hosts")
        }
        chain.proceed(req)
    }

    fun isCleartextAllowedUrl(url: String): Boolean {
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        return parsed.isHttps || isCleartextAllowedHost(parsed.host)
    }

    fun isCleartextAllowedHost(rawHost: String): Boolean {
        val host = rawHost.trim().trimStart('[').trimEnd(']').lowercase(Locale.US)
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
            return true
        }
        val ipv4 = parseIpv4(host)
        if (ipv4 != null) {
            return isPrivateOrLocalIpv4(ipv4)
        }
        if (host.contains(':')) {
            val ipv6 = parseIpv6(host)
            if (ipv6 != null) {
                return isPrivateOrLocalIpv6(ipv6)
            }
        }
        return false
    }

    internal fun isTailscaleIp(rawHost: String): Boolean {
        val host = rawHost.trim().trimStart('[').trimEnd(']').lowercase(Locale.US)
        val ipv4 = parseIpv4(host)
        if (ipv4 != null) {
            // CGNAT 100.64.0.0/10 (Tailscale IPv4 range)
            return ipv4[0] == 100 && (ipv4[1] and 0xC0) == 64
        }
        if (host.startsWith("fd7a:115c:a1e0:")) {
            return true
        }
        return false
    }

    private fun isPrivateOrLocalIpv4(octets: IntArray): Boolean {
        val b0 = octets[0]
        val b1 = octets[1]
        return when {
            b0 == 127 -> true // 127.0.0.0/8 loopback
            b0 == 10 -> true // 10.0.0.0/8 RFC 1918
            b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12 RFC 1918
            b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 RFC 1918
            b0 == 100 && (b1 and 0xC0) == 64 -> true // 100.64.0.0/10 CGNAT / Tailscale
            b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local
            else -> false
        }
    }

    private fun isPrivateOrLocalIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val isLoopback = (0 until 15).all { bytes[it] == 0.toByte() } && bytes[15] == 1.toByte()
        if (isLoopback) return true
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        // fc00::/7 Unique Local Address (includes Tailscale fd7a::)
        if ((first and 0xFE) == 0xFC) return true
        // fe80::/10 Link-local
        if (first == 0xFE && (second and 0xC0) == 0x80) return true
        return false
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            val num = part.toIntOrNull() ?: return null
            if (num !in 0..255) return null
            out[i] = num
        }
        return out
    }

    private fun parseIpv6(host: String): ByteArray? {
        // Only pass bracketless IPv6 literals (must contain ':') so InetAddress never performs DNS.
        if (!host.contains(':') || !host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) {
            return null
        }
        return runCatching {
            val addr = InetAddress.getByName(host)
            when (addr) {
                is Inet6Address -> addr.address
                is Inet4Address -> null
                else -> null
            }
        }.getOrNull()
    }
}

/**
 * Pure Kotlin parser mirroring Silan's `resolveRemotePairingTarget` and `readPairingAppLink`
 * (`packages/shared/src/remote.ts`).
 *
 * Accepts:
 * 1. Direct URL: `https://<host>/pair#token=<token>` (or `?token=...`, or LAN `http://192.168.x.x:<port>/pair#token=...`)
 * 2. Hosted forwarding URL: `https://<hosted>/pair?host=<encodedOrigin>&label=<label>#token=<token>`
 * 3. App deep link: `silan://pair?pairingUrl=<encodedUrl>` (and channel schemes like `silan-dev://`)
 */
object SilanPairingUrlParser {
    private const val PAIRING_TOKEN_PARAM = "token"
    private const val HOSTED_HOST_PARAM = "host"
    private const val HOSTED_LABEL_PARAM = "label"
    private const val APP_LINK_PARAM = "pairingUrl"
    private val APP_LINK_SCHEME_REGEX = Regex("^silan(?:-[a-z]+)?$")
    private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z\\d+-]*://")

    fun parse(rawInput: String): SilanPairingParseResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.EmptyInput)
        }
        val unwrapped = unwrapAppLink(trimmed)
        if (unwrapped != null) {
            // Prevent nested silan:// links from recursing.
            if (unwrapAppLink(unwrapped) != null) {
                return SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl)
            }
            return parseHttpPairingUrl(unwrapped)
        }
        return parseHttpPairingUrl(trimmed)
    }

    fun parseManual(hostInput: String, pairingCode: String): SilanPairingParseResult {
        val hostTrimmed = hostInput.trim()
        if (hostTrimmed.isEmpty()) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.MissingHost)
        }
        val codeTrimmed = pairingCode.trim()
        if (codeTrimmed.isEmpty()) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.MissingCode)
        }
        val normalizedBase = normalizeBaseUrl(hostTrimmed) ?: return parseBaseUrlError(hostTrimmed)
        if (!SilanNetworkPolicy.isCleartextAllowedUrl(normalizedBase)) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed)
        }
        return SilanPairingParseResult.Success(
            SilanPairingTarget(
                serverBaseUrl = normalizedBase,
                oneTimeToken = codeTrimmed,
                label = null,
            ),
        )
    }

    /** Extracts the inner `pairingUrl` query param from a `silan://pair?pairingUrl=...` deep link. */
    fun unwrapAppLink(rawInput: String): String? {
        val uri = runCatching { URI(rawInput.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (!APP_LINK_SCHEME_REGEX.matches(scheme)) return null
        if (uri.host?.lowercase(Locale.US) != "pair") return null
        val path = uri.rawPath.orEmpty()
        if (path.isNotEmpty() && path != "/") return null
        val params = parseQueryParams(uri.rawQuery)
        return params[APP_LINK_PARAM]?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun parseHttpPairingUrl(rawUrl: String): SilanPairingParseResult {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl)
        val scheme = uri.scheme?.lowercase(Locale.US)
            ?: return SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl)
        if (scheme !in setOf("http", "https", "ws", "wss")) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.UnsupportedProtocol)
        }

        val httpEquivalent = toHttpSchemeUrl(trimmed, scheme)
        val parsed = httpEquivalent.toHttpUrlOrNull()
            ?: return SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl)

        val queryParams = parseQueryParams(parsed.encodedQuery)
        val hashParams = parseQueryParams(parsed.encodedFragment)
        val token = hashParams[PAIRING_TOKEN_PARAM]?.trim()?.takeIf { it.isNotEmpty() }
            ?: queryParams[PAIRING_TOKEN_PARAM]?.trim()?.takeIf { it.isNotEmpty() }

        val hostedHost = queryParams[HOSTED_HOST_PARAM]?.trim()?.takeIf { it.isNotEmpty() }
        val hostedLabel = queryParams[HOSTED_LABEL_PARAM]?.trim()?.takeIf { it.isNotEmpty() }

        if (hostedHost != null) {
            if (token == null) {
                return SilanPairingParseResult.Failure(SilanPairingParseError.MissingToken)
            }
            val normalizedHosted = normalizeBaseUrl(hostedHost) ?: return parseBaseUrlError(hostedHost)
            if (!SilanNetworkPolicy.isCleartextAllowedUrl(normalizedHosted)) {
                return SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed)
            }
            return SilanPairingParseResult.Success(
                SilanPairingTarget(
                    serverBaseUrl = normalizedHosted,
                    oneTimeToken = token,
                    label = hostedLabel,
                ),
            )
        }

        if (token == null) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.MissingToken)
        }

        val baseUrl = formatOrigin(parsed)
        if (!SilanNetworkPolicy.isCleartextAllowedUrl(baseUrl)) {
            return SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed)
        }
        return SilanPairingParseResult.Success(
            SilanPairingTarget(
                serverBaseUrl = baseUrl,
                oneTimeToken = token,
                label = hostedLabel,
            ),
        )
    }

    private fun normalizeBaseUrl(rawHost: String): String? {
        val withoutLeadingSlashes = rawHost.trim().trimStart('/')
        if (withoutLeadingSlashes.isEmpty()) return null
        val withScheme = if (SCHEME_PREFIX_REGEX.containsMatchIn(withoutLeadingSlashes)) {
            withoutLeadingSlashes
        } else {
            "https://$withoutLeadingSlashes"
        }
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme !in setOf("http", "https", "ws", "wss")) return null
        val httpUrl = toHttpSchemeUrl(withScheme, scheme).toHttpUrlOrNull() ?: return null
        return formatOrigin(httpUrl)
    }

    private fun parseBaseUrlError(rawHost: String): SilanPairingParseResult.Failure {
        val withoutLeadingSlashes = rawHost.trim().trimStart('/')
        val uri = runCatching { URI(withoutLeadingSlashes) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.US)
        return if (scheme != null && scheme !in setOf("http", "https", "ws", "wss") &&
            SCHEME_PREFIX_REGEX.containsMatchIn(withoutLeadingSlashes)
        ) {
            SilanPairingParseResult.Failure(SilanPairingParseError.UnsupportedProtocol)
        } else {
            SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl)
        }
    }

    private fun toHttpSchemeUrl(url: String, scheme: String): String = when (scheme) {
        "ws" -> "http" + url.substring(2)
        "wss" -> "https" + url.substring(3)
        else -> url
    }

    /** Formats `scheme://host[:nonDefaultPort]` without trailing slash. */
    private fun formatOrigin(url: HttpUrl): String {
        val hostPart = if (url.host.contains(':')) "[${url.host}]" else url.host
        val isDefaultPort = (url.scheme == "https" && url.port == 443) ||
            (url.scheme == "http" && url.port == 80)
        return if (isDefaultPort) {
            "${url.scheme}://$hostPart"
        } else {
            "${url.scheme}://$hostPart:${url.port}"
        }
    }

    private fun parseQueryParams(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = urlDecode(rawKey)
            if (key.isNotEmpty() && !result.containsKey(key)) {
                result[key] = urlDecode(rawVal)
            }
        }
        return result
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
}
