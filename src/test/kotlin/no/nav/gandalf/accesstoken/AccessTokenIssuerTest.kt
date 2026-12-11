package no.nav.gandalf.accesstoken

import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.stubFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.verify
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.kotest.assertions.asClue
import io.kotest.matchers.date.before
import io.kotest.matchers.shouldBe
import junit.framework.TestCase
import no.nav.gandalf.SpringBootWireMockSetup
import no.nav.gandalf.TestKeySelector
import no.nav.gandalf.accesstoken.AccessTokenIssuer.Companion.OIDC_DURATION_TIME
import no.nav.gandalf.accesstoken.AccessTokenIssuer.Companion.OIDC_VERSION
import no.nav.gandalf.accesstoken.AccessTokenIssuer.Companion.getIdentType
import no.nav.gandalf.accesstoken.oauth.OidcObject
import no.nav.gandalf.accesstoken.oauth.OidcObject.Companion.AUTHTIME_CLAIM
import no.nav.gandalf.accesstoken.oauth.OidcObject.Companion.AZP_CLAIM
import no.nav.gandalf.accesstoken.oauth.OidcObject.Companion.RESOURCETYPE_CLAIM
import no.nav.gandalf.accesstoken.oauth.OidcObject.Companion.VERSION_CLAIM
import no.nav.gandalf.accesstoken.saml.SamlObject
import no.nav.gandalf.config.LocalIssuer
import no.nav.gandalf.config.OidcExchangeDeniedException
import no.nav.gandalf.config.OidcExchangePolicy
import no.nav.gandalf.model.AccessTokenResponse
import no.nav.gandalf.model.IdentType
import no.nav.gandalf.service.ExchangeTokenService
import no.nav.gandalf.utils.AZUREAD_JWKS_URL
import no.nav.gandalf.utils.OPENAM_JWKS_URL
import no.nav.gandalf.utils.diffTokens
import no.nav.gandalf.utils.getAlteredSamlToken
import no.nav.gandalf.utils.getAlteredSamlTokenWithEksternBrukerOgAuthLevel
import no.nav.gandalf.utils.getAlteredSamlTokenWithInternBrukerOgAuthLevel
import no.nav.gandalf.utils.getAzureAdOIDC
import no.nav.gandalf.utils.getDpSamlToken
import no.nav.gandalf.utils.getIDASelvutstedtSaml
import no.nav.gandalf.utils.getIDPortenTokenAcrHigh
import no.nav.gandalf.utils.getMaskinportenToken
import no.nav.gandalf.utils.getOpenAmAndDPSamlExchangePair
import no.nav.gandalf.utils.getOpenAmOIDC
import no.nav.gandalf.utils.getSamlToken
import no.nav.gandalf.utils.getTokenDingsAzureADB2CToken
import no.nav.gandalf.utils.getTokenDingsIdportenToken
import org.junit.Assert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Date

private const val ACCESS_TOKEN_TYPE = "bearer"

@ActiveProfiles("test")
@DirtiesContext
class AccessTokenIssuerTest : SpringBootWireMockSetup() {
    @Autowired
    private lateinit var env: LocalIssuer

    @Autowired
    private lateinit var issuer: AccessTokenIssuer

    @Test
    @Throws(Exception::class)
    fun `'Token validation' issue and validate OIDC token`() {
        val username = "n123456"
        val token = issuer.issueToken(username)
        TestCase.assertNotNull(token)
        val jwt = token.jwtClaimsSet
        TestCase.assertEquals(jwt.subject, username)
        TestCase.assertEquals(jwt.getClaim(AZP_CLAIM), username)
        TestCase.assertEquals(jwt.issuer, issuer.issuer)
        TestCase.assertEquals(jwt.getStringClaim(VERSION_CLAIM), OIDC_VERSION)
        TestCase.assertTrue(jwt.jwtid != null)
        TestCase.assertTrue(jwt.getClaim(RESOURCETYPE_CLAIM) == IdentType.INTERNBRUKER.value)
        // sjekk audience
        val audience = token.jwtClaimsSet.audience
        TestCase.assertEquals(2, audience.size)
        TestCase.assertEquals(audience[0], username)
        TestCase.assertEquals("preprod.local", audience[1])
        // sjekk time settings
        TestCase.assertEquals(0, jwt.notBeforeTime.compareTo(jwt.issueTime))
        TestCase.assertEquals(jwt.getLongClaim(AUTHTIME_CLAIM) as Long, jwt.issueTime.time / 1000)
        TestCase.assertEquals((jwt.expirationTime.time - jwt.issueTime.time) / 1000, OIDC_DURATION_TIME)
        // Test response
        val (_, token_type, expires_in) = AccessTokenResponse(oidcToken = token)
        TestCase.assertTrue(expires_in == OIDC_DURATION_TIME)
        TestCase.assertTrue(token_type.equals(ACCESS_TOKEN_TYPE, ignoreCase = true))
        // test validation
        assertDoesNotThrow {
            issuer.validateOidcToken(token.serialize())
            TestCase.assertTrue(true)
        }
    }

    @Test
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.BEFORE_METHOD)
    fun `Validate OpenAm OIDC`() {
        val oidcToken: String = getOpenAmOIDC()
        assertDoesNotThrow {
            val signedJWT = SignedJWT.parse(oidcToken)
            val claimSet = signedJWT.jwtClaimsSet
            issuer.validateOidcToken(oidcToken, claimSet.issueTime)
            assertTrue(true)
        }
        verify(getRequestedFor(urlEqualTo(OPENAM_JWKS_URL)))
    }

    @Test
    fun `Validate AzureAd OIDC`() {
        val oidcToken: String = getAzureAdOIDC()
        val signedJWT: SignedJWT
        try {
            signedJWT = SignedJWT.parse(oidcToken)
            val claimSet = signedJWT.jwtClaimsSet
            issuer.validateOidcToken(oidcToken, claimSet.issueTime)
            assertTrue(true)
        } catch (e: java.lang.Exception) {
            fail { e.printStackTrace().toString() }
        }
        verify(getRequestedFor(urlEqualTo(AZUREAD_JWKS_URL)))
    }

    @Test
    fun `Exchange Valid SAML To OIDC Token`() {
        val samlToken: String = getSamlToken()
        // get notOnOrAfter Date
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        val beforeAfter: Long = 2
        val now: ZonedDateTime = samlObj.notOnOrAfter!!.minusSeconds(beforeAfter)
        val subject: String? = samlObj.nameID
        // exchangeToken med valid date
        val token = issuer.exchangeSamlToOidcToken(samlToken, now)
        assertTrue(token.jwtClaimsSet.expirationTime != null)
        assertTrue(token.jwtClaimsSet.subject == subject)
        assertTrue(token.jwtClaimsSet.audience.size == 2)
        assertTrue(token.jwtClaimsSet.audience.contains(samlObj.nameID))
        assertEquals(token.jwtClaimsSet.getClaim("azp"), samlObj.consumerId)
        // Test response
        val response = ExchangeTokenService().getResponseFrom(token)
        assertTrue(response.expires_in == beforeAfter + AccessTokenIssuer.EXCHANGE_TOKEN_EXTENDED_TIME)
        assertTrue(response.token_type.equals(ACCESS_TOKEN_TYPE, ignoreCase = true))
    }

    @Test
    @Throws(Exception::class)
    fun `Exchange Valid IDA Selvutstedt Token`() {
        val notOnOrAfter = ZonedDateTime.parse("2018-06-06T09:58:18.472Z")
        val beforeAfter: Long = 2
        val now = notOnOrAfter.minusSeconds(beforeAfter)
        // exchangeToken med valid date
        val token = issuer.exchangeSamlToOidcToken(getIDASelvutstedtSaml(), now)
        assertTrue(token.jwtClaimsSet.expirationTime != null)
        assertTrue(token.jwtClaimsSet.subject == "Z991643")
        // Test response
        val response = ExchangeTokenService().getResponseFrom(token)
        assertTrue(response.expires_in == beforeAfter + AccessTokenIssuer.EXCHANGE_TOKEN_EXTENDED_TIME)
        assertTrue(response.token_type.equals(ACCESS_TOKEN_TYPE, ignoreCase = true))
    }

    @Test
    fun `Get SAML Authentication Level Test`() {
        val now = ZonedDateTime.parse("2018-05-07T10:21:59Z").minusSeconds(5)
        val samlObj = SamlObject(now)
        // exchangeToken med valid date
        Assert.assertThrows(RuntimeException::class.java) {
            samlObj.read(getAlteredSamlTokenWithEksternBrukerOgAuthLevel())
            samlObj.validate(issuer.getKeySelector())
            // feiler i valideringen, men gjøre ikke noe for det som skal testes her
            assertTrue(issuer.getAuthenticationLevel(samlObj).equals("Level3", ignoreCase = true))
        }
        Assert.assertThrows(RuntimeException::class.java) {
            samlObj.read(getAlteredSamlTokenWithInternBrukerOgAuthLevel())
            samlObj.validate(issuer.getKeySelector())
            // feiler i valideringen som jo er riktig, men det gjør ikke noe for det som skal testes her
            assertTrue(issuer.getAuthenticationLevel(samlObj) == null)
        }
    }

    @Test
    fun `Exchange SAML to Oidc - condition NotOnOrAfter should fail`() {
        val samlToken = getSamlToken()
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        val now: ZonedDateTime = samlObj.notOnOrAfter!!.plusSeconds(65)
        // exchangeToken med invalid date
        val nowWithSkew = now.toInstant().minusSeconds(samlObj.getMaxClockSkew())
        val exception: RuntimeException =
            Assert.assertThrows(RuntimeException::class.java) {
                issuer.exchangeSamlToOidcToken(samlToken, now)
            }
        val expectedMessage =
            "{\"error_description\":\"Invalid SAML token: condition notOnOrAfter: ${samlObj.notOnOrAfter}, " +
                "is not on or after: $nowWithSkew\",\"error\":\"invalid_request\"}"
        val actualMessage = exception.message
        assertEquals(expectedMessage, actualMessage!!)
    }

    @Test
    fun `Exchange SAML Token Condition NotAfter`() {
        val samlToken = getSamlToken()
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        val notOnOrAfter: ZonedDateTime? = samlObj.notOnOrAfter
        val now = notOnOrAfter!!.plusSeconds(62)
        // exchangeToken med invalid date
        val nowWithSkew = now.toInstant().minusSeconds(samlObj.getMaxClockSkew())
        val exception: RuntimeException =
            Assert.assertThrows(RuntimeException::class.java) {
                issuer.exchangeSamlToOidcToken(samlToken, now)
            }
        val expectedMessage =
            "{\"error_description\":\"Invalid SAML token: condition notOnOrAfter: $notOnOrAfter, " +
                "is not on or after: $nowWithSkew\",\"error\":\"invalid_request\"}"
        val actualMessage = exception.message
        assertEquals(expectedMessage, actualMessage!!)
    }

    @Test
    fun `Exchange SAML Token Condition NotBefore`() {
        val samlToken = getSamlToken()
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        val notBefore: ZonedDateTime? = samlObj.dateNotBefore
        val now = notBefore!!.minusSeconds(65)
        // exchangeToken med invalid date
        val nowWithSkew = now.toInstant().plusSeconds(samlObj.getMaxClockSkew())
        val exception: RuntimeException =
            Assert.assertThrows(RuntimeException::class.java) {
                issuer.exchangeSamlToOidcToken(samlToken, now)
            }
        val expectedMessage =
            "{\"error_description\":\"Invalid SAML token: condition " +
                "nbf: $notBefore, is before: $nowWithSkew\",\"error\":\"invalid_request\"}"
        val actualMessage = exception.message
        assertEquals(expectedMessage, actualMessage!!)
    }

    @Test
    fun `Exchange SAML Token Altered`() {
        val samlToken: String = getAlteredSamlToken()
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        val notOnOrAfter: ZonedDateTime? = samlObj.notOnOrAfter
        val now = notOnOrAfter!!.minusSeconds(2)
        // exchangeToken med altered samlToken
        val exception: RuntimeException =
            Assert.assertThrows(RuntimeException::class.java) {
                issuer.exchangeSamlToOidcToken(samlToken, now)
            }
        val expectedMessage =
            "{\"error_description\":\"Invalid SAML token: Signature validation failed on reference #SAML-4161a46a-ebc3-403f-9d3d-4eff65a070ae\",\"error\":\"invalid_request\"}"
        val actualMessage = exception.message
        assertEquals(expectedMessage, actualMessage!!)
    }

    @Test
    fun `Issue And Validate SAML Token`() {
        val samlToken = issuer.issueSamlToken("srvPDP", "srvPDP", AccessTokenIssuer.DEFAULT_SAML_AUTHLEVEL)
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        val keySelector = TestKeySelector()
        assertDoesNotThrow {
            samlObj.validate(keySelector)
        }
    }

    @Test
    fun `Issue SAML And Compare To Datapower SAML`() {
        assertDoesNotThrow {
            val dpSamlToken: String = getDpSamlToken()
            val samlObj = SamlObject()
            samlObj.read(dpSamlToken)
            val samlToken =
                issuer.issueSamlToken(
                    env.issuerUsername,
                    env.issuerUsername,
                    AccessTokenIssuer.DEFAULT_SAML_AUTHLEVEL,
                    samlObj.issueInstant!!,
                )
            val diff: List<String>? = diffTokens(dpSamlToken, samlToken)
            val realDiff: MutableList<String> = ArrayList()
            diff!!.forEach { line ->
                if (hasDifferences(line)) {
                    realDiff.add(line)
                    println("#Diff: $line")
                }
            }
            assertTrue(realDiff.size == 0)
            println("NO diff")
        }
    }

    @Test
    fun `Exchange OIDC To SAML Token`() {
        assertDoesNotThrow {
            val signedJWT = issuer.issueToken(env.issuerUsername)
            val oidcToken = signedJWT.serialize()
            val samlToken = issuer.exchangeOidcToSamlToken(oidcToken, env.issuerUsername)
            val samlObj = SamlObject()
            samlObj.read(samlToken)
            samlObj.validate(issuer.getKeySelector())
            assertTrue(samlObj.nameID.equals(env.issuerUsername, ignoreCase = true))
            assertTrue(samlObj.issuer.equals(AccessTokenIssuer.SAML_ISSUER, ignoreCase = true))
            val oidcObj = OidcObject(oidcToken)
            assertTrue(samlObj.nameID.equals(oidcObj.subject, ignoreCase = true))
            assertTrue(samlObj.identType.equals(oidcObj.resourceType, ignoreCase = true))
            assertTrue(samlObj.authenticationLevel.equals("0"))
            // sjekk auth level (denne blir satt til 0 -> default) og tidspunkt
        }
    }

    @Test
    fun `Filter Isso Issuer from others to make compare`() {
        val isso = issuer.filterIssoInternIssuer()
        assert(isso != null)
        assert(isso!!.issuer.contains(AccessTokenIssuer.ISSO_OIDC_ISSUER))
    }

    @Test
    fun `Exchange OpenAm OIDC To SAML Token`() {
        val l: List<String> = getOpenAmAndDPSamlExchangePair()
        val oidcToken = l[0]
        val dpSamlToken = l[1]
        try {
            val oidcObj = OidcObject(oidcToken)
            val samlObj = SamlObject()
            samlObj.read(dpSamlToken)
            println("Oidc token issued at: " + AccessTokenIssuer.toZonedDateTime(oidcObj.issueTime))
            println("Saml token issued at: " + samlObj.issueInstant)
            val samlToken =
                issuer.exchangeOidcToSamlToken(oidcToken, samlObj.consumerId, OidcObject.toDate(samlObj.issueInstant))
            val diff: List<String>? = diffTokens(dpSamlToken, samlToken)
            val realDiff: MutableList<String> = ArrayList()
            diff!!.forEach { line ->
                // filter known differences (Signature node er filtrert ut allerede)
                if (line.contains("Assertion Attribute ID has different") &&
                    line.contains("token2 has SAML-") ||
                    line.contains("saml2:Assertion has child saml2:AuthnStatement") ||
                    line.contains("Attribute NameFormat has different") ||
                    line.contains("Node saml2:Attribute:authenticationLevel token1 has textcontent 4 token2 has 0") ||
                    line.contains("Node saml2:SubjectConfirmationData Attribute NotBefore has different content: token1 has 2018-10-18T07:27:29Z token2 has 2018-10-18T07:27:32Z") ||
                    line.contains("Node saml2:SubjectConfirmationData Attribute NotOnOrAfter has different content: token1 has 2018-10-18T08:22:38Z token2 has 2018-10-18T08:23:08Z") ||
                    line.contains("Node saml2:Conditions Attribute NotBefore has different content: token1 has 2018-10-18T07:27:29Z token2 has 2018-10-18T07:27:32Z") ||
                    line.contains("Node saml2:Conditions Attribute NotOnOrAfter has different content: token1 has 2018-10-18T08:22:38Z token2 has 2018-10-18T08:23:08Z")
                ) {
                    println("NO diff")
                } else {
                    realDiff.add(line)
                    println("#Diff: $line")
                }
            }
            assertTrue(realDiff.size == 0)
        } catch (e: Exception) {
            fail(e.message)
        }
    }

    @Test
    fun `reject direct ID-porten token for standalone validation`() {
        assertRejectedByValidation(getIDPortenTokenAcrHigh())
    }

    @Test
    fun `reject Maskinporten token for standalone validation`() {
        assertRejectedByValidation(getMaskinportenToken())
    }

    private fun assertRejectedByValidation(token: String) {
        val claims = SignedJWT.parse(token).jwtClaimsSet
        val exception = assertThrows<IllegalArgumentException> { issuer.validateOidcToken(token, claims.issueTime) }
        exception.message shouldBe "Validation failed: the oidcToken is issued by unknown issuer: ${claims.issuer}"
    }

    @Test
    fun `Validate that the right IdentType get set`() {
        val srvUser = "srvUser"
        val samhandler = listOf("102010292")
        val internalUsers = listOf("justAUser", "10202928", "n10939", "n1093998", "9jhsnog", "n291029", "N291029")
        val externalUsers = listOf("12345678953")

        assertEquals(IdentType.SYSTEMRESSURS.value, getIdentType(srvUser))
        internalUsers.forEach {
            assertEquals(IdentType.INTERNBRUKER.value, getIdentType(it))
        }
        samhandler.forEach {
            assertEquals(IdentType.SAMHANDLER.value, getIdentType(it))
        }
        externalUsers.forEach {
            assertEquals(IdentType.EKSTERNBRUKER.value, getIdentType(it, "4"))
            assertEquals(IdentType.EKSTERNBRUKER.value, getIdentType(it, "3"))
        }
        assertThrows<RuntimeException> {
            externalUsers.forEach {
                assertEquals(IdentType.EKSTERNBRUKER.value, getIdentType(it, "1"))
                assertEquals(IdentType.EKSTERNBRUKER.value, getIdentType(it, "0"))
                assertEquals(IdentType.EKSTERNBRUKER.value, getIdentType(it, "5"))
            }
        }
    }

    @Test
    fun `if token is for identType InternBruker authlevel should be 4`() {
        val signedJWT = issuer.issueToken("F123456")
        val jwt = signedJWT.serialize()
        val saml = issuer.exchangeOidcToSamlToken(jwt, "serviceUser1", signedJWT.jwtClaimsSet.issueTime)

        SamlObject().apply { read(saml) }.asClue {
            it.issuer shouldBe "IS02"
            it.nameID shouldBe "F123456"
            it.identType shouldBe "InternBruker"
            it.authenticationLevel shouldBe "4"
            it.consumerId shouldBe "serviceUser1"
        }
    }

    @Test
    fun `if token is for identType SystemBruker authlevel should be 0`() {
        val signedJWT = issuer.issueToken("srvDoh")
        val jwt = signedJWT.serialize()
        val saml = issuer.exchangeOidcToSamlToken(jwt, "serviceUser1", signedJWT.jwtClaimsSet.issueTime)

        SamlObject().apply { read(saml) }.asClue {
            it.issuer shouldBe "IS02"
            it.nameID shouldBe "srvDoh"
            it.identType shouldBe "Systemressurs"
            it.authenticationLevel shouldBe "0"
            it.consumerId shouldBe "serviceUser1"
        }
    }

    @Test
    fun `exchange jwt from tokendings and idporten to SAML`() {
        val jwt = getTokenDingsIdportenToken()
        val claims = SignedJWT.parse(jwt).jwtClaimsSet

        val saml = issuer.exchangeOidcToSamlToken(jwt, "serviceUser1", claims.issueTime)

        SamlObject().apply { read(saml) }.asClue {
            it.issuer shouldBe "IS02"
            it.nameID shouldBe claims.claims["pid"]
            it.identType shouldBe "EksternBruker"
            it.authenticationLevel shouldBe "4"
            it.auditTrackingId shouldBe claims.jwtid
            it.consumerId shouldBe "serviceUser1"
        }
    }

    @Test
    fun `exchange oidc from tokendings and Azure AD B2C to SAML`() {
        val jwt = getTokenDingsAzureADB2CToken()
        val claims = SignedJWT.parse(jwt).jwtClaimsSet

        val saml = issuer.exchangeOidcToSamlToken(jwt, "serviceUser1", claims.issueTime)

        SamlObject().apply { read(saml) }.asClue {
            it.issuer shouldBe "IS02"
            it.nameID shouldBe claims.subject
            it.identType shouldBe "EksternBruker"
            it.authenticationLevel shouldBe "4"
            it.auditTrackingId shouldBe claims.jwtid
            it.consumerId shouldBe "serviceUser1"
        }
    }

    @ParameterizedTest
    @CsvSource("idporten-loa-substantial,3", "idporten-loa-high,4")
    fun `authorized ID-porten exchange preserves authentication level`(
        acr: String,
        expectedLevel: String,
    ) {
        val key = RSAKeyGenerator(2048).keyID("test-idporten-$acr").generate()
        stubFor(get(urlEqualTo(IDPORTEN_JWKS_PATH)).atPriority(1).willReturn(okJson(JWKSet(key.toPublicJWK()).toString())))
        val now = Instant.now()
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer("https://test.idporten.no")
                .subject("test-user")
                .audience("test-idporten-client")
                .claim("pid", "00000000000")
                .claim("acr", acr)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .build()
        val header = JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build()
        val token = SignedJWT(header, claims).apply { sign(RSASSASigner(key)) }
        val saml = issuer.exchangeOidcToSamlToken(token.serialize(), "serviceUser1", claims.issueTime)

        SamlObject().apply { read(saml) }.asClue {
            it.issuer shouldBe "IS02"
            it.nameID shouldBe "00000000000"
            it.identType shouldBe "EksternBruker"
            it.authenticationLevel shouldBe expectedLevel
            it.consumerId shouldBe "serviceUser1"
        }
    }

    @ParameterizedTest
    @CsvSource("srvPDP,unapproved-caller", "srvDatapower,srvPDP")
    fun `rejects exchange when caller or audience is not authorized`(
        subject: String,
        caller: String,
    ) {
        val jwt = issuer.issueToken(subject)
        val exception =
            assertThrows<OidcExchangeDeniedException> {
                issuer.exchangeOidcToSamlToken(jwt.serialize(), caller, jwt.jwtClaimsSet.issueTime)
            }
        exception.message shouldBe "JWT-to-SAML exchange is not allowed for this caller, issuer and audience"
    }

    @Test
    fun `rejects exchange of a signed ID-porten token with no audience`() {
        val token = getIDPortenTokenAcrHigh()
        val claims = SignedJWT.parse(token).jwtClaimsSet
        val exception = assertThrows<OidcExchangeDeniedException> { issuer.exchangeOidcToSamlToken(token, "serviceUser1", claims.issueTime) }
        exception.message shouldBe "JWT-to-SAML exchange is not allowed for this caller, issuer and audience"
    }

    @Test
    fun `matches exchange caller case-insensitively`() {
        val jwt = issuer.issueToken("srvPDP")
        val saml = issuer.exchangeOidcToSamlToken(jwt.serialize(), "SRVPDP", jwt.jwtClaimsSet.issueTime)

        SamlObject().apply { read(saml) }.consumerId shouldBe "SRVPDP"
    }

    @Test
    fun `ignores trailing slash when matching exchange issuer`() {
        val policy =
            OidcExchangePolicy().apply {
                rules = listOf(OidcExchangePolicy.Rule("srvPDP", "https://issuer.example/", "aud"))
            }

        policy.permits("srvPDP", "https://issuer.example", listOf("aud")) shouldBe true
        policy.permits("srvPDP", "https://other.example", listOf("aud")) shouldBe false
    }

    @Test
    fun `reject Maskinporten token for SAML exchange`() {
        val token = getMaskinportenToken()
        val claims = SignedJWT.parse(token).jwtClaimsSet
        val exception = assertThrows<IllegalArgumentException> { issuer.exchangeOidcToSamlToken(token, "serviceUser1", claims.issueTime) }

        exception.message shouldBe "Validation failed: the oidcToken is issued by unknown issuer: ${claims.issuer}"
    }

    @Test
    fun `issueSamlToken - saml token should be issued 3 seconds into the future`() {
        val samlToken = issuer.issueSamlToken("srvPDP", "srvPDP", AccessTokenIssuer.DEFAULT_SAML_AUTHLEVEL)
        val samlObj = SamlObject()
        samlObj.read(samlToken)
        // skew 3 seconds into the future
        samlObj.dateNotBefore?.toInstant() shouldBe before(Instant.now().minusSeconds(2))
    }

    @Test
    fun `exchangeOidcToSaml - saml token should be issued 3 seconds into the future`() {
        val token = issuer.issueToken(env.issuerUsername).serialize()
        TestCase.assertNotNull(token)
        val samlToken = issuer.exchangeOidcToSamlToken(token, env.issuerUsername)
        val samlObj = SamlObject()
        samlObj.read(samlToken)

        // skew 3 seconds into the future
        samlObj.dateNotBefore?.toInstant() shouldBe before(Instant.now().minusSeconds(2))
    }
}

internal fun hasDifferences(line: String) =
    !(
        attributeIdDifferences(line) ||
            notBeforeSubjectConfirmationDataHasDifferences(line) ||
            notOnOrAfterSubjectConfirmationDataHasDifferences(line) ||
            notBeforeConditionDifferences(line) ||
            notOnOrAfterConditionHasDifferences(line)
    )

internal fun attributeIdDifferences(line: String) =
    line.contains(
        "Assertion Attribute ID has different",
    ) &&
        line.contains("token2 has SAML-")

internal fun notBeforeSubjectConfirmationDataHasDifferences(line: String) =
    line.contains(
        "Node saml2:SubjectConfirmationData Attribute NotBefore has different content: token1 has 2018-10-24T08:58:33Z token2 has 2018-10-24T08:58:36Z",
    )

internal fun notOnOrAfterSubjectConfirmationDataHasDifferences(line: String) =
    line.contains(
        "Node saml2:SubjectConfirmationData Attribute NotOnOrAfter has different content: token1 has 2018-10-24T09:58:39Z token2 has 2018-10-24T09:58:36Z",
    )

internal fun notBeforeConditionDifferences(line: String) =
    line.contains(
        "Node saml2:Conditions Attribute NotBefore has different content: token1 has 2018-10-24T08:58:33Z token2 has 2018-10-24T08:58:36Z",
    )

internal fun notOnOrAfterConditionHasDifferences(line: String) =
    line.contains(
        "Node saml2:Conditions Attribute NotOnOrAfter has different content: token1 has 2018-10-24T09:58:39Z token2 has 2018-10-24T09:58:36Z",
    )
