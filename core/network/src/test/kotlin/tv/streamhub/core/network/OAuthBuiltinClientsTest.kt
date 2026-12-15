package tv.streamhub.core.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class OAuthBuiltinClientsTest {

    @After
    fun tearDown() {
        OAuthBuiltinClients.setOverridesForTest()
    }

    @Test
    fun `buildTwitchActivateQrUrl appends device-code when absent and preserves when present`() {
        val appended = OAuthBuiltinClients.buildTwitchActivateQrUrl(
            verificationUri = "https://www.twitch.tv/activate",
            userCode = "WXYZ-1234",
        )
        assertEquals("https://www.twitch.tv/activate?public=true&device-code=WXYZ-1234", appended)

        val preserved = OAuthBuiltinClients.buildTwitchActivateQrUrl(
            verificationUri = "https://www.twitch.tv/activate?device-code=ABCD1234",
            userCode = "ABCD1234",
        )
        assertEquals("https://www.twitch.tv/activate?device-code=ABCD1234", preserved)
    }

    @Test
    fun `encodeLanRelayState round-trips private RFC1918 and loopback addresses`() {
        val nonce = OAuthPkceHelper.generatePair().state
        val vkState = OAuthBuiltinClients.encodeLanRelayState(
            nonce = nonce,
            platform = Platform.VK_VIDEO,
            lanIpv4 = "192.168.1.42",
            port = 8765,
        )
        assertNotNull(vkState)
        assertTrue(vkState!!.matches(Regex("^[A-Za-z0-9_-]{32,128}$")))

        val decodedVk = OAuthBuiltinClients.decodeLanRelayState(vkState)
        assertEquals(
            OAuthBuiltinClients.DecodedLanRelayTarget(Platform.VK_VIDEO, "192.168.1.42", 8765),
            decodedVk,
        )

        val kickState = OAuthBuiltinClients.encodeLanRelayState(
            nonce = nonce,
            platform = Platform.KICK,
            lanIpv4 = "10.0.2.15",
            port = 9000,
        )
        assertEquals(
            OAuthBuiltinClients.DecodedLanRelayTarget(Platform.KICK, "10.0.2.15", 9000),
            OAuthBuiltinClients.decodeLanRelayState(kickState!!),
        )

        val rfc172 = OAuthBuiltinClients.encodeLanRelayState(
            nonce = nonce,
            platform = Platform.KICK,
            lanIpv4 = "172.16.5.9",
            port = 8765,
        )
        assertNotNull(rfc172)

        val loopback = OAuthBuiltinClients.encodeLanRelayState(
            nonce = nonce,
            platform = Platform.VK_VIDEO,
            lanIpv4 = "127.0.0.1",
            port = 8765,
        )
        assertNotNull(loopback)
    }

    @Test
    fun `encodeLanRelayState and decodeLanRelayState reject public IPs and privileged ports`() {
        val nonce = OAuthPkceHelper.generatePair().state
        assertNull(OAuthBuiltinClients.encodeLanRelayState(nonce, Platform.KICK, "8.8.8.8", 8765))
        assertNull(OAuthBuiltinClients.encodeLanRelayState(nonce, Platform.KICK, "172.32.0.1", 8765))
        assertNull(OAuthBuiltinClients.encodeLanRelayState(nonce, Platform.KICK, "192.169.1.1", 8765))
        assertNull(OAuthBuiltinClients.encodeLanRelayState(nonce, Platform.KICK, "192.168.1.1", 80))
        assertNull(OAuthBuiltinClients.encodeLanRelayState(nonce, Platform.TWITCH, "192.168.1.1", 8765))
        // Crafted public IP hex (8.8.8.8 = 08080808)
        assertNull(OAuthBuiltinClients.decodeLanRelayState("${nonce}__k__08080808__8765"))
    }

    @Test
    fun `resolveEffectiveClientId prefers custom override and falls back to builtin`() {
        OAuthBuiltinClients.setOverridesForTest(
            twitch = "builtin_twitch_pub",
            kick = "builtin_kick_pub",
            vk = "builtin_vk_pub",
        )
        assertEquals("builtin_twitch_pub", OAuthBuiltinClients.resolveEffectiveClientId(Platform.TWITCH, ""))
        assertEquals("user_custom", OAuthBuiltinClients.resolveEffectiveClientId(Platform.TWITCH, " user_custom "))
        assertTrue(OAuthBuiltinClients.isUsingBuiltinClientId(Platform.KICK, ""))
        assertEquals("builtin_vk_pub", OAuthBuiltinClients.resolveEffectiveClientId(Platform.VK_VIDEO, ""))
    }
}
