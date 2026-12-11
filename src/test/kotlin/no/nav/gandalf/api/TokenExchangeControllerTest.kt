package no.nav.gandalf.api

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.annotation.PostConstruct
import no.nav.gandalf.SpringBootWireMockSetup
import no.nav.gandalf.accesstoken.AccessTokenIssuer
import no.nav.gandalf.utils.ControllerUtil
import no.nav.gandalf.utils.DATAPOWER_SAML_BASE64_ENCODED
import no.nav.gandalf.utils.EXCHANGE
import no.nav.gandalf.utils.EXCHANGE_DIFI
import no.nav.gandalf.utils.GRANT_TYPE
import no.nav.gandalf.utils.REQUESTED_TOKEN_TYPE
import no.nav.gandalf.utils.SAML_TOKEN
import no.nav.gandalf.utils.SCOPE
import no.nav.gandalf.utils.SUBJECT_TOKEN
import no.nav.gandalf.utils.SUBJECT_TOKEN_TYPE
import no.nav.gandalf.utils.TOKEN
import no.nav.gandalf.utils.TOKEN_TYPE
import no.nav.gandalf.utils.getOpenAmAndDPSamlExchangePair
import org.apache.hc.client5.http.entity.UrlEncodedFormEntity
import org.apache.hc.core5.http.io.entity.EntityUtils
import org.apache.hc.core5.http.message.BasicNameValuePair
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath

private val objectMapper = ObjectMapper()

@ActiveProfiles("test")
@DirtiesContext
class TokenExchangeControllerTest : SpringBootWireMockSetup() {
    @Autowired
    private lateinit var issuer: AccessTokenIssuer

    @PostConstruct
    fun setup() {
        val controllerUtil = ControllerUtil()
        // controllerUtil.setupKnownIssuers()
        controllerUtil.setupOverride()
    }

    // Path: /token/exchange
    @Test
    fun `Get Valid SAML and Exchange to OIDC`() {
        val result =
            mvc
                .perform(
                    MockMvcRequestBuilders
                        .get(SAML_TOKEN)
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
                ).andExpect(MockMvcResultMatchers.status().isOk)
                .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.access_token").isString)
                .andReturn()

        val mockedToken = objectMapper.readValue(result.response.contentAsString, MockTokenTest::class.java)

        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange"),
                            BasicNameValuePair(
                                REQUESTED_TOKEN_TYPE,
                                "urn:ietf:params:oauth:token-type:access_token",
                            ),
                            BasicNameValuePair(SUBJECT_TOKEN, mockedToken.access_token),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:saml2"),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isOk)
            .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.access_token").isString)
            .andExpect(jsonPath("$.token_type").value("Bearer"))
            .andExpect(jsonPath("$.expires_in").isNumber)
            .andExpect(jsonPath("$.issued_token_type").value("urn:ietf:params:oauth:token-type:access_token"))
    }

    @Test
    fun `Get Valid SAML and Exchange to OIDC with Querry parmams should return 415`() {
        val result =
            mvc
                .perform(
                    MockMvcRequestBuilders
                        .get(SAML_TOKEN)
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
                ).andExpect(MockMvcResultMatchers.status().isOk)
                .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.access_token").isString)
                .andReturn()

        val mockedToken = objectMapper.readValue(result.response.contentAsString, MockTokenTest::class.java)

        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .param(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange")
                    .param(REQUESTED_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:access_token")
                    .param(SUBJECT_TOKEN, mockedToken.access_token)
                    .param(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:saml2")
                    .with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isUnsupportedMediaType)
    }

    @Test
    fun `Get Token Exchange SAML to OIDC fail with bad-request with expired token`() {
        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange"),
                            BasicNameValuePair(
                                REQUESTED_TOKEN_TYPE,
                                "urn:ietf:params:oauth:token-type:access_token",
                            ),
                            BasicNameValuePair(SUBJECT_TOKEN, DATAPOWER_SAML_BASE64_ENCODED),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:saml2"),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isBadRequest)
            .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value(INVALID_REQUEST))
            .andExpect(
                jsonPath("$.error_description").isString,
            )
    }

    @Test
    fun `Missing or Unknown Grant type Token Exchange`() {
        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(
                                REQUESTED_TOKEN_TYPE,
                                "urn:ietf:params:oauth:token-type:access_token",
                            ),
                            BasicNameValuePair(SUBJECT_TOKEN, DATAPOWER_SAML_BASE64_ENCODED),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:saml2"),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isBadRequest)
            .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value(INVALID_REQUEST))
            .andExpect(jsonPath("$.error_description").value("Unknown grant_type"))
    }

    @Test
    fun `Missing Subject Token - Token Exchange`() {
        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange"),
                            BasicNameValuePair(
                                REQUESTED_TOKEN_TYPE,
                                "urn:ietf:params:oauth:token-type:access_token",
                            ),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:saml2"),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isBadRequest)
            .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value(INVALID_REQUEST))
            .andExpect(jsonPath("$.error_description").value("Missing subject_token in request"))
    }

    @Test
    fun `OIDC to SAML Exchange Successfully`() {
        val result =
            mvc
                .perform(
                    MockMvcRequestBuilders
                        .get(TOKEN)
                        .param(GRANT_TYPE, "client_credentials")
                        .param(SCOPE, "openid")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
                ).andExpect(MockMvcResultMatchers.status().isOk)
                .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(MockMvcResultMatchers.header().stringValues("Cache-Control", "no-store"))
                .andExpect(MockMvcResultMatchers.header().stringValues("Pragma", "no-cache"))
                .andExpect(jsonPath("$.access_token").isString)
                .andExpect(jsonPath("$.token_type").value(TOKEN_TYPE))
                .andExpect(jsonPath("$.expires_in").value(3600))
                .andReturn()

        val mockedToken = objectMapper.readValue(result.response.contentAsString, MockTokenTest::class.java)

        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange"),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:access_token"),
                            BasicNameValuePair(SUBJECT_TOKEN, mockedToken.access_token),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isOk)
            .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.access_token").isString)
            .andExpect(jsonPath("$.token_type").value("Bearer"))
            .andExpect(jsonPath("$.expires_in").isNumber)
            .andExpect(jsonPath("$.issued_token_type").value("urn:ietf:params:oauth:token-type:saml2"))
    }

    @Test
    fun `OIDC to SAML Exchange - Validation Faild with exipred token`() {
        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange"),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:access_token"),
                            BasicNameValuePair(SUBJECT_TOKEN, getOpenAmAndDPSamlExchangePair()[0]),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvPDP", "password")),
            ).andExpect(MockMvcResultMatchers.status().isBadRequest)
            .andExpect(MockMvcResultMatchers.content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value(INVALID_REQUEST))
            .andExpect(jsonPath("$.error_description").value("Validation failed: token has expired"))
    }

    @Test
    fun `OIDC to SAML Exchange - denied for unapproved caller`() {
        val token = issuer.issueToken("srvDatapower").serialize()
        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(EXCHANGE)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .formPostBody(
                        listOf(
                            BasicNameValuePair(GRANT_TYPE, "urn:ietf:params:oauth:grant-type:token-exchange"),
                            BasicNameValuePair(SUBJECT_TOKEN_TYPE, "urn:ietf:params:oauth:token-type:access_token"),
                            BasicNameValuePair(SUBJECT_TOKEN, token),
                        ),
                    ).with(SecurityMockMvcRequestPostProcessors.httpBasic("srvDatapower", "password")),
            ).andExpect(MockMvcResultMatchers.status().isForbidden)
            .andExpect(jsonPath("$.error").value(UNAUTHORIZED_CLIENT))
            .andExpect(jsonPath("$.error_description").value("JWT-to-SAML exchange is not allowed for this caller, issuer and audience"))
    }

    @ParameterizedTest
    @ValueSource(strings = [EXCHANGE_DIFI, "$EXCHANGE_DIFI/"])
    fun `Difi token exchange is no longer available`(path: String) {
        mvc
            .perform(
                MockMvcRequestBuilders
                    .post(path)
                    .with(SecurityMockMvcRequestPostProcessors.httpBasic("srvDatapower", "password")),
            ).andExpect(MockMvcResultMatchers.status().isNotFound)
    }
}

internal fun MockHttpServletRequestBuilder.formPostBody(formBody: List<BasicNameValuePair>) =
    this.content(
        EntityUtils.toString(
            UrlEncodedFormEntity(formBody),
        ),
    )

@JsonIgnoreProperties(ignoreUnknown = true)
data class MockTokenTest(
    @JsonProperty("access_token")
    val access_token: String,
)
