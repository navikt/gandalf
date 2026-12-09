package no.nav.gandalf.probe

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StsTokenProbeTest {
    @Test
    fun `sends the SAML token back in standard base64`() {
        val requests = mutableListOf<Pair<String, Map<String, String>>>()
        val result =
            StsTokenProbe.verify { endpoint, fields ->
                requests.add(endpoint to fields)
                when (requests.size) {
                    1 -> """{"access_token":"oidc"}"""
                    2 -> """{"access_token":"-_8=","issued_token_type":"urn:ietf:params:oauth:token-type:saml2"}"""
                    else -> """{"access_token":"oidc2","issued_token_type":"urn:ietf:params:oauth:token-type:access_token"}"""
                }
            }

        assertNull(result)
        assertEquals(listOf("token", "token/exchange", "token/exchange"), requests.map { it.first })
        assertEquals("oidc", requests[1].second["subject_token"])
        assertEquals("+/8=", requests[2].second["subject_token"])
    }

    @Test
    fun `stops on an unexpected token type without reporting its contents`() {
        var requests = 0
        val result =
            StsTokenProbe.verify { _, _ ->
                requests++
                """{"access_token":"test-value","issued_token_type":"unexpected"}"""
            }

        assertEquals(2, requests)
        assertEquals("exchange OIDC to SAML failed (IllegalStateException)", result)
    }
}
