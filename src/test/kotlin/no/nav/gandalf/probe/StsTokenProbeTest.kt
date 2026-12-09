package no.nav.gandalf.probe

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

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

    @Test
    fun `reports the HTTP status when issuing the OIDC token fails`() {
        val result = StsTokenProbe.verify { _, _ -> throw StsTokenProbe.UnexpectedStatus(503) }

        assertEquals("issue OIDC failed (HTTP 503)", result)
    }

    @Test
    fun `reports the stage when exchanging SAML back to OIDC fails`() {
        var requests = 0
        val result =
            StsTokenProbe.verify { _, _ ->
                when (++requests) {
                    1 -> """{"access_token":"oidc"}"""
                    2 -> """{"access_token":"-_8=","issued_token_type":"urn:ietf:params:oauth:token-type:saml2"}"""
                    else -> throw StsTokenProbe.UnexpectedStatus(401)
                }
            }

        assertEquals(3, requests)
        assertEquals("exchange SAML to OIDC failed (HTTP 401)", result)
    }

    @Test
    fun `reports a missing access token when issuing the OIDC token`() {
        val result = StsTokenProbe.verify { _, _ -> """{"token_type":"Bearer"}""" }

        assertEquals("issue OIDC failed (IllegalStateException)", result)
    }

    @Test
    fun `targets the dev STS unless a base URL is configured`() {
        assertEquals("https://security-token-service.nais.preprod.local/rest/v1/sts/", StsTokenProbe.baseUri(null).toString())
        assertEquals("https://security-token-service.nais.preprod.local/rest/v1/sts/", StsTokenProbe.baseUri(" ").toString())
        assertEquals("http://localhost:8080/rest/v1/sts/", StsTokenProbe.baseUri("http://localhost:8080/rest/v1/sts").toString())
        assertEquals(
            "http://localhost:8080/rest/v1/sts/token/exchange",
            StsTokenProbe.baseUri("http://localhost:8080/rest/v1/sts/").resolve("token/exchange").toString(),
        )
    }

    @Test
    fun `builds a basic authorization header from valid credentials`() {
        assertEquals("Basic dXNlcjpwYXNz", StsTokenProbe.basicAuthorization("user", "pass"))
    }

    @ParameterizedTest
    @CsvSource(value = ["NULL,pass", "' ',pass", "us:er,pass", "user,NULL", "user,' '"], nullValues = ["NULL"])
    fun `rejects missing or invalid credentials`(
        username: String?,
        password: String?,
    ) {
        assertNull(StsTokenProbe.basicAuthorization(username, password))
    }
}
