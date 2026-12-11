package no.nav.gandalf.accesstoken

import no.nav.gandalf.TestKeySelector
import no.nav.gandalf.WireMockInitializer
import no.nav.gandalf.accesstoken.saml.SamlObject
import no.nav.gandalf.keystore.KeyStoreReader
import no.nav.gandalf.keystore.X509KeySelector
import no.nav.gandalf.utils.getAlteredSamlToken
import no.nav.gandalf.utils.getSamlToken
import org.junit.Assert
import org.junit.Assert.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.ContextConfiguration
import org.xml.sax.SAXException
import java.time.ZonedDateTime
import javax.xml.crypto.KeySelector
import javax.xml.crypto.KeySelectorException
import javax.xml.crypto.dsig.SignatureMethod
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMValidateContext
import javax.xml.crypto.dsig.keyinfo.KeyInfoFactory
import javax.xml.parsers.DocumentBuilderFactory

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = [WireMockInitializer::class])
@DirtiesContext
class SamlObjectTest {
    @Autowired
    private lateinit var keySelector: KeySelector

    @Autowired
    private lateinit var keyStoreReader: KeyStoreReader

    @Autowired
    private lateinit var x509KeySelector: X509KeySelector

    @Test
    fun `Read SAML Token`() {
        // read saml token
        val samlObj = SamlObject()
        samlObj.read(getSamlToken())
        assertTrue(samlObj.issuer != null && samlObj.issuer.equals("IS02"))
        assertTrue(samlObj.nameID != null && samlObj.nameID.equals("srvsecurity-token-"))
        assertTrue(samlObj.dateNotBefore != null && samlObj.dateNotBefore!!.compareTo(ZonedDateTime.parse("2019-05-14T07:47:06.255Z")) == 0)
        assertTrue(samlObj.notOnOrAfter != null && samlObj.notOnOrAfter!!.compareTo(ZonedDateTime.parse("2019-05-14T08:47:06.255Z")) == 0)
        assertTrue(samlObj.consumerId != null && samlObj.consumerId.equals("srvsecurity-token-"))
        assertTrue(samlObj.identType != null && samlObj.identType.equals("Systemressurs"))
        assertTrue(samlObj.authenticationLevel != null && samlObj.authenticationLevel.equals("0"))
    }

    @Test
    fun `rejects SAML containing a doctype`() {
        assertThrows<SAXException> {
            SamlObject().read("<!DOCTYPE Assertion><Assertion/>")
        }
    }

    @Test
    fun `rejects non-fragment signature reference during validation`() {
        val externalReference =
            getSamlToken().replace(
                "URI=\"#SAML-4161a46a-ebc3-403f-9d3d-4eff65a070ae\"",
                "URI=\"https://example.invalid/reference.xml\"",
            )
        val samlObject = SamlObject(ZonedDateTime.parse("2019-05-14T08:47:04.255Z"))
        samlObject.read(externalReference)

        val exception =
            assertThrows<OAuthException> {
                samlObject.validate(keySelector)
            }

        assertTrue(exception.message!!.contains("non-local reference"))
    }

    @Test
    fun `rejects signature reference without URI during validation`() {
        val missingReferenceUri = getSamlToken().replace("URI=\"#SAML-4161a46a-ebc3-403f-9d3d-4eff65a070ae\"", "")
        val samlObject = SamlObject(ZonedDateTime.parse("2019-05-14T08:47:04.255Z"))
        samlObject.read(missingReferenceUri)

        val exception =
            assertThrows<OAuthException> {
                samlObject.validate(keySelector)
            }

        assertTrue(exception.message!!.contains("non-local reference"))
    }

    @Test
    fun `rejects signature reference to a different ID in the document`() {
        val token = getSamlToken().replace("URI=\"#SAML-4161a46a-ebc3-403f-9d3d-4eff65a070ae\"", "URI=\"#another-id\"")
        val samlObject = SamlObject(ZonedDateTime.parse("2019-05-14T08:47:04.255Z"))
        samlObject.read(token)

        val exception = assertThrows<OAuthException> { samlObject.validate(keySelector) }
        assertTrue(exception.message!!.contains("does not reference the assertion"))
    }

    @Test
    fun `rejects document whose root is not an assertion`() {
        val exception = assertThrows<OAuthException> { SamlObject().read("<Envelope>${getSamlToken()}</Envelope>") }
        assertTrue(exception.message!!.contains("Expected a SAML assertion"))
    }

    @Test
    fun `rejects forged assertion wrapping the signed original`() {
        val original = getSamlToken()
        val signature = Regex("<Signature xmlns=\"http://www.w3.org/2000/09/xmldsig#\">.*?</Signature>", RegexOption.DOT_MATCHES_ALL).find(original)!!.value
        val forged =
            original
                .replace(signature, "")
                .replace("ID=\"SAML-4161a46a-ebc3-403f-9d3d-4eff65a070ae\"", "ID=\"forged\"")
                .replace("srvsecurity-token-</saml2:NameID>", "forged-subject</saml2:NameID>")
                .replace("</saml2:Assertion>", "$original</saml2:Assertion>")
        val samlObject = SamlObject(ZonedDateTime.parse("2019-05-14T08:47:04.255Z"))
        samlObject.read(forged)

        assertThrows<OAuthException> { samlObject.validate(keySelector) }
        Assert.assertEquals("forged-subject", samlObject.nameID)
    }

    @Test
    fun `rejects assertion with more than one signature`() {
        val token = getSamlToken()
        val signature = Regex("<Signature xmlns=\"http://www.w3.org/2000/09/xmldsig#\">.*?</Signature>", RegexOption.DOT_MATCHES_ALL).find(token)!!.value
        val samlObject = SamlObject(ZonedDateTime.parse("2019-05-14T08:47:04.255Z"))
        samlObject.read(token.replace(signature, signature + signature))

        val exception = assertThrows<OAuthException> { samlObject.validate(keySelector) }
        assertTrue(exception.message!!.contains("Expected one assertion signature"))
    }

    @Test
    fun `rejects untrusted signing certificate for RSA-SHA256`() {
        val keyInfoFactory = KeyInfoFactory.getInstance("DOM")
        val keyInfo = keyInfoFactory.newKeyInfo(listOf(keyInfoFactory.newX509Data(listOf(keyStoreReader.signingCertificate))))
        val method = XMLSignatureFactory.getInstance("DOM").newSignatureMethod(SignatureMethod.RSA_SHA256, null)
        val context = DOMValidateContext(keySelector, DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument())

        assertThrows<KeySelectorException> { x509KeySelector.select(keyInfo, KeySelector.Purpose.VERIFY, method, context) }
    }

    @Test
    fun `validates SAML token with same-document signature reference`() {
        val notOnOrAfter = ZonedDateTime.parse("2019-05-14T08:47:06.255Z")
        val now = notOnOrAfter.minusSeconds(2)
        assertDoesNotThrow {
            // read and validate saml token with now = notOnOrAfter - 2 seconds
            val samlObj = SamlObject(now)
            samlObj.read(getSamlToken())
            samlObj.validate(keySelector)
        }
    }

    @Test
    fun `Read And Validate Altered SAML Token`() {
        val notOnOrAfter = ZonedDateTime.parse("2019-05-14T08:47:06.255Z")
        val now = notOnOrAfter.minusSeconds(2)
        Assert.assertThrows(OAuthException::class.java) {
            // read and validate saml token with now = notOnOrAfter - 2 seconds
            val samlObj = SamlObject(now)
            samlObj.read(getAlteredSamlToken())
            assertTrue(samlObj.nameID != null && samlObj.nameID.equals("srvsecurity-token-tull"))
            samlObj.validate(keySelector)
        }
    }

    @Test
    fun `Read And Validate Invalid SAML Token`() {
        Assert.assertThrows(OAuthException::class.java) {
            // saml token has notOnOrAfter = "2018-05-07T10:21:59Z"
            val samlObj = SamlObject()
            samlObj.read(getSamlToken())
            samlObj.validate(keySelector)
        }
    }

    @Test
    @Throws(Exception::class)
    fun `Issue Signed SAML Token`() {
        val samlIssued = SamlObject()
        samlIssued.issuer = "ISO2"
        samlIssued.setDuration(3600)
        samlIssued.nameID = "srvPDP"
        samlIssued.authenticationLevel = "0"
        samlIssued.consumerId = "srvPDP"
        samlIssued.identType = "Systemressurs"
        val samlToken = samlIssued.getSignedSaml(keyStoreReader)
        val samlRead = SamlObject()
        samlRead.read(samlToken)
        assertTrue(samlIssued.id.equals(samlRead.id))
        assertTrue(samlIssued.issuer.equals(samlRead.issuer))
        assertTrue(samlIssued.nameID.equals(samlRead.nameID))
        assertTrue(samlIssued.dateNotBefore!!.compareTo(samlRead.dateNotBefore) == 0)
        assertTrue(samlIssued.notOnOrAfter!!.compareTo(samlRead.notOnOrAfter) == 0)
        assertTrue(samlIssued.issueInstant!!.compareTo(samlRead.issueInstant) == 0)
        assertTrue(samlIssued.authenticationLevel.equals(samlRead.authenticationLevel))
        assertTrue(samlIssued.consumerId.equals(samlRead.consumerId))
        assertTrue(samlIssued.identType.equals(samlRead.identType))
        assertTrue(samlIssued.id.equals(samlRead.id))
    }

    @Test
    @Throws(Exception::class)
    fun `Issue And Validate SAML Token`() {
        var samlObj = SamlObject()
        samlObj.issuer = "ISO2"
        samlObj.setDuration(3600)
        samlObj.nameID = "srvPDP"
        samlObj.authenticationLevel = "0"
        samlObj.consumerId = "srvPDP"
        samlObj.identType = "Systemressurs"
        val samlToken = samlObj.getSignedSaml(keyStoreReader)
        samlObj = SamlObject()
        samlObj.read(samlToken)
        val keySelector = TestKeySelector()
        assertDoesNotThrow {
            samlObj.validate(keySelector)
        }
    }
}
