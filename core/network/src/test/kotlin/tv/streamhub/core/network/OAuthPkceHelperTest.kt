package tv.streamhub.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthPkceHelperTest {

    @Test
    fun `computes RFC 7636 S256 test vector accurately without padding`() {
        // Official RFC 7636 Appendix B test vector
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, OAuthPkceHelper.computeS256Challenge(verifier))
    }

    @Test
    fun `generates unique URL-safe high-entropy PKCE pairs`() {
        val p1 = OAuthPkceHelper.generatePair()
        val p2 = OAuthPkceHelper.generatePair()

        assertTrue(p1.codeVerifier.length >= 64)
        assertTrue(p1.state.length >= 32)
        assertFalse(p1.codeVerifier.contains('='))
        assertFalse(p1.codeChallenge.contains('='))
        assertNotEquals(p1.codeVerifier, p2.codeVerifier)
        assertNotEquals(p1.state, p2.state)
        assertEquals(OAuthPkceHelper.computeS256Challenge(p1.codeVerifier), p1.codeChallenge)
    }
}
