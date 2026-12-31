package com.dualplane.inkglass

import com.dualplane.inkglass.beam.InkBeamClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for InkGlass v14.10.0 Public Edition InkBeam transport normalization,
 * relay metadata parsing, and transport classification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InkGlassV1410PublicTest {

    @Test
    fun normalizeBaseUrlHandlesBareHostAndTrailingSlash() {
        assertEquals("http://192.168.1.42:18802", InkBeamClient.normalizeBaseUrl("192.168.1.42:18802/"))
        assertEquals("https://beam.example.com", InkBeamClient.normalizeBaseUrl("  https://beam.example.com/// "))
        assertEquals("", InkBeamClient.normalizeBaseUrl("   "))
    }

    @Test
    fun transportNameForClassifiesAllTransports() {
        assertEquals("ADB Tunnel", InkBeamClient.transportNameFor("http://127.0.0.1:18802"))
        assertEquals("LAN Wi-Fi", InkBeamClient.transportNameFor("http://192.168.0.12:18802"))
        assertEquals("Tailscale", InkBeamClient.transportNameFor("http://100.80.10.5:18802"))
        assertEquals("Custom Relay", InkBeamClient.transportNameFor("https://relay.example.org"))
    }

    @Test
    fun parseMetaJsonParsesSelfHostedRelaySchema() {
        val raw = """{"ok":true,"has_image":true,"id":"1798700000-abcd1234","ts":1798700000,"device":"Pixel 9","mime":"image/jpeg","size":42100}"""
        val meta = InkBeamClient.parseMetaJson(raw)
        assertNotNull(meta)
        assertEquals("1798700000-abcd1234", meta!!.id)
        assertEquals("Pixel 9", meta.device)
        assertEquals("image/jpeg", meta.mime)
        assertEquals(42100, meta.size)

        assertNull(InkBeamClient.parseMetaJson("""{"ok":true,"has_image":false}"""))
        assertNull(InkBeamClient.parseMetaJson("""{"ok":false,"id":"123"}"""))
    }
}
