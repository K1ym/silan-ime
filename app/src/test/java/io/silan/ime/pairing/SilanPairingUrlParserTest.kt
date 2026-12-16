package io.silan.ime.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilanPairingUrlParserTest {

    @Test
    fun parsesDirectHttpsHashTokenUrl() {
        val res = SilanPairingUrlParser.parse(
            "https://my-mac.tail1234.ts.net/pair#token=Q8RZ3NWD5KTC",
        )
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("https://my-mac.tail1234.ts.net", target.serverBaseUrl)
        assertEquals("Q8RZ3NWD5KTC", target.oneTimeToken)
        assertEquals(SilanTransportKind.TAILSCALE, target.transportKind)
        assertFalse(target.isCleartext)
        assertFalse(target.toString().contains("Q8RZ3NWD5KTC"))
    }

    @Test
    fun parsesDirectHttpsQueryTokenAndCustomPort() {
        val res = SilanPairingUrlParser.parse(
            "https://env-1.connect.silan.sh:8443/pair?token=TOKEN_QUERY_123",
        )
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("https://env-1.connect.silan.sh:8443", target.serverBaseUrl)
        assertEquals("TOKEN_QUERY_123", target.oneTimeToken)
        assertEquals(SilanTransportKind.SILAN_CONNECT, target.transportKind)
    }

    @Test
    fun parsesDirectLanHttpUrl() {
        val res = SilanPairingUrlParser.parse(
            "http://192.168.1.42:3773/pair#token=LAN_TOKEN_99",
        )
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("http://192.168.1.42:3773", target.serverBaseUrl)
        assertEquals("LAN_TOKEN_99", target.oneTimeToken)
        assertEquals(SilanTransportKind.LAN, target.transportKind)
        assertTrue(target.isCleartext)
    }

    @Test
    fun parsesHostedForwardingUrlWithHostAndLabel() {
        val res = SilanPairingUrlParser.parse(
            "https://app.silan.sh/pair?host=https%3A%2F%2Fstudio.tailnet.ts.net&label=Mac%20Studio#token=HOSTED_CODE_7",
        )
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("https://studio.tailnet.ts.net", target.serverBaseUrl)
        assertEquals("HOSTED_CODE_7", target.oneTimeToken)
        assertEquals("Mac Studio", target.label)
        assertEquals(SilanTransportKind.TAILSCALE, target.transportKind)
    }

    @Test
    fun parsesHostedForwardingUrlWithoutSchemeOnHost() {
        val res = SilanPairingUrlParser.parse(
            "https://app.silan.sh/pair?host=workstation.tailnet.ts.net:8443#token=CODE_NO_SCHEME",
        )
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("https://workstation.tailnet.ts.net:8443", target.serverBaseUrl)
        assertEquals("CODE_NO_SCHEME", target.oneTimeToken)
    }

    @Test
    fun unwrapsSilanAppDeepLink() {
        val inner = "https://my-mac.tail1234.ts.net/pair#token=DEEP_LINK_TOK"
        val deepLink = "silan://pair?pairingUrl=https%3A%2F%2Fmy-mac.tail1234.ts.net%2Fpair%23token%3DDEEP_LINK_TOK"
        assertEquals(inner, SilanPairingUrlParser.unwrapAppLink(deepLink))

        val res = SilanPairingUrlParser.parse(deepLink)
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("https://my-mac.tail1234.ts.net", target.serverBaseUrl)
        assertEquals("DEEP_LINK_TOK", target.oneTimeToken)
    }

    @Test
    fun unwrapsChannelVariantAppDeepLinkHostingForwardUrl() {
        val deepLink =
            "silan-dev://pair?pairingUrl=https%3A%2F%2Fapp.silan.sh%2Fpair%3Fhost%3Dhttp%253A%252F%252F10.0.0.5%253A3773%23token%3DDEV_TOK"
        val res = SilanPairingUrlParser.parse(deepLink)
        assertTrue(res is SilanPairingParseResult.Success)
        val target = (res as SilanPairingParseResult.Success).target
        assertEquals("http://10.0.0.5:3773", target.serverBaseUrl)
        assertEquals("DEV_TOK", target.oneTimeToken)
        assertEquals(SilanTransportKind.LAN, target.transportKind)
    }

    @Test
    fun convertsWssAndWsToHttpsAndHttp() {
        val wss = SilanPairingUrlParser.parse("wss://my-box.example.com/pair#token=WSS_TOK")
        assertTrue(wss is SilanPairingParseResult.Success)
        assertEquals("https://my-box.example.com", (wss as SilanPairingParseResult.Success).target.serverBaseUrl)

        val wsLan = SilanPairingUrlParser.parse("ws://192.168.0.10:3773/pair#token=WS_TOK")
        assertTrue(wsLan is SilanPairingParseResult.Success)
        assertEquals("http://192.168.0.10:3773", (wsLan as SilanPairingParseResult.Success).target.serverBaseUrl)
    }

    @Test
    fun rejectsCleartextPublicHosts() {
        val publicHttp = SilanPairingUrlParser.parse("http://example.com/pair#token=TOK")
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed),
            publicHttp,
        )

        val publicIpHttp = SilanPairingUrlParser.parse("http://8.8.8.8:3773/pair#token=TOK")
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed),
            publicIpHttp,
        )

        val hostedPublicHttp = SilanPairingUrlParser.parse(
            "https://app.silan.sh/pair?host=http%3A%2F%2Fexample.com%3A3773#token=TOK",
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed),
            hostedPublicHttp,
        )
    }

    @Test
    fun allowsPrivateLocalAndTailnetCleartextRanges() {
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("localhost"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("macbook.local"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("127.0.0.1"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("10.12.34.56"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("172.16.0.1"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("172.31.255.254"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("192.168.1.50"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("100.64.0.1"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("100.127.255.254"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("::1"))
        assertTrue(SilanNetworkPolicy.isCleartextAllowedHost("fd7a:115c:a1e0::1"))

        assertFalse(SilanNetworkPolicy.isCleartextAllowedHost("172.15.0.1"))
        assertFalse(SilanNetworkPolicy.isCleartextAllowedHost("172.32.0.1"))
        assertFalse(SilanNetworkPolicy.isCleartextAllowedHost("100.63.255.255"))
        assertFalse(SilanNetworkPolicy.isCleartextAllowedHost("100.128.0.1"))
        assertFalse(SilanNetworkPolicy.isCleartextAllowedHost("example.com"))
        assertFalse(SilanNetworkPolicy.isCleartextAllowedHost("1.1.1.1"))
    }

    @Test
    fun rejectsMalformedEmptyMissingTokenAndUnsupportedSchemes() {
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.EmptyInput),
            SilanPairingUrlParser.parse("   "),
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.MissingToken),
            SilanPairingUrlParser.parse("https://my-mac.tail1234.ts.net/pair"),
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.UnsupportedProtocol),
            SilanPairingUrlParser.parse("ftp://my-mac.ts.net/pair#token=ABC"),
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl),
            SilanPairingUrlParser.parse("not a url at all"),
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.InvalidUrl),
            SilanPairingUrlParser.parse("silan://pair?pairingUrl=silan%3A%2F%2Fpair%3FpairingUrl%3Dhttps%253A%252F%252Fa.b"),
        )
    }

    @Test
    fun parsesManualHostAndCode() {
        val ok = SilanPairingUrlParser.parseManual("my-mac.tail1234.ts.net", "Q8RZ3NWD5KTC")
        assertTrue(ok is SilanPairingParseResult.Success)
        val target = (ok as SilanPairingParseResult.Success).target
        assertEquals("https://my-mac.tail1234.ts.net", target.serverBaseUrl)
        assertEquals("Q8RZ3NWD5KTC", target.oneTimeToken)

        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.MissingHost),
            SilanPairingUrlParser.parseManual("", "ABC"),
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.MissingCode),
            SilanPairingUrlParser.parseManual("https://my-mac.ts.net", "  "),
        )
        assertEquals(
            SilanPairingParseResult.Failure(SilanPairingParseError.CleartextPublicHostNotAllowed),
            SilanPairingUrlParser.parseManual("http://public.example.com", "ABC"),
        )
    }

    @Test
    fun zxingDecoderRoundTripsPairingUrlFromLumaBuffer() {
        val pairingUrl = "https://my-mac.tail1234.ts.net/pair#token=ZXING_ROUNDTRIP_12"
        val size = 240
        val matrix = QRCodeWriter().encode(pairingUrl, BarcodeFormat.QR_CODE, size, size)
        val luma = ByteArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (matrix.get(x, y)) 0x10.toByte() else 0xF0.toByte()
        }
        val decoded = SilanQrDecoder().decodeLuma(luma, size, size)
        assertEquals(pairingUrl, decoded)

        val parsed = SilanPairingUrlParser.parse(decoded!!)
        assertTrue(parsed is SilanPairingParseResult.Success)
        val target = (parsed as SilanPairingParseResult.Success).target
        assertEquals("https://my-mac.tail1234.ts.net", target.serverBaseUrl)
        assertEquals("ZXING_ROUNDTRIP_12", target.oneTimeToken)
    }
}
