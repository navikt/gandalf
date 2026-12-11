package no.nav.gandalf.accesstoken.saml

import com.nimbusds.oauth2.sdk.OAuth2Error
import no.nav.gandalf.accesstoken.ClockSkew
import no.nav.gandalf.accesstoken.OAuthException
import no.nav.gandalf.keystore.KeyStoreReader
import no.nav.gandalf.xml.SecureXml
import org.slf4j.LoggerFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.xml.crypto.KeySelector
import javax.xml.crypto.MarshalException
import javax.xml.crypto.XMLStructure
import javax.xml.crypto.dsig.CanonicalizationMethod
import javax.xml.crypto.dsig.DigestMethod
import javax.xml.crypto.dsig.Reference
import javax.xml.crypto.dsig.SignatureMethod
import javax.xml.crypto.dsig.Transform
import javax.xml.crypto.dsig.XMLSignature
import javax.xml.crypto.dsig.XMLSignatureException
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMSignContext
import javax.xml.crypto.dsig.dom.DOMValidateContext
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec
import javax.xml.crypto.dsig.spec.TransformParameterSpec
import javax.xml.parsers.ParserConfigurationException
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

class SamlObject : ClockSkew {
    var issuer: String? = null
    var id: String? = null
        private set
    var nameID: String? = null
    var dateNotBefore: ZonedDateTime? = null
    var notOnOrAfter: ZonedDateTime? = null
        private set
    var issueInstant: ZonedDateTime? = null
    var now: ZonedDateTime
    var authenticationLevel: String? = null
    var consumerId: String? = null
    var identType: String? = null
    var auditTrackingId: String? = null
    private lateinit var assertion: Element
    val format: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT // DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");
    private val log = LoggerFactory.getLogger(javaClass)

    constructor() {
        // this.now = ZonedDateTime.now();
        now = ZonedDateTime.parse(ZonedDateTime.now().format(format))
        setId("SAML-" + UUID.randomUUID().toString())
    }

    constructor(now: ZonedDateTime) {
        this.now = ZonedDateTime.parse(now.format(format))
        setId("SAML-" + UUID.randomUUID().toString())
    }

    @Throws(ParserConfigurationException::class, SAXException::class, IOException::class)
    fun read(samlToken: String?) {
        log.info("Reading SAML token from String")
        val docBuilder = SecureXml.documentBuilder()
        assertion = docBuilder.parse(InputSource(StringReader(samlToken!!))).documentElement
        if (assertion.namespaceURI != SAML_NAMESPACE || assertion.localName != "Assertion") {
            reject("Expected a SAML assertion")
        }

        id = assertion.attribute("ID")
        issueInstant = assertion.attribute("IssueInstant")?.let(ZonedDateTime::parse)
        issuer = assertion.children("Issuer").singleOrNull()?.textContent
        val subject = assertion.children("Subject").singleOrNull()
        nameID = subject?.children("NameID")?.singleOrNull()?.textContent
        val conditions = assertion.children("Conditions").singleOrNull()
        dateNotBefore = conditions?.attribute("NotBefore")?.let(ZonedDateTime::parse)
        notOnOrAfter = conditions?.attribute("NotOnOrAfter")?.let(ZonedDateTime::parse)

        val attributes = assertion.children("AttributeStatement").flatMap { it.children("Attribute") }.toList()

        fun attributeValue(name: String): String? =
            attributes
                .filter { it.getAttribute("Name") == name }
                .singleOrNull()
                ?.children("AttributeValue")
                ?.singleOrNull()
                ?.textContent

        authenticationLevel = attributeValue("authenticationLevel")
        consumerId = attributeValue("consumerId")
        identType = attributeValue("identType")
        auditTrackingId = attributeValue("auditTrackingId")
    }

    private fun Element.attribute(name: String): String? = getAttribute(name).takeIf { it.isNotBlank() }

    private fun Element.children(
        name: String,
        namespace: String = SAML_NAMESPACE,
    ): Sequence<Element> =
        generateSequence(firstChild, Node::getNextSibling)
            .filterIsInstance<Element>()
            .filter { it.localName == name && it.namespaceURI == namespace }

    private fun reject(reason: String): Nothing {
        val message = "Invalid SAML token: $reason"
        log.warn(message)
        throw OAuthException(OAuth2Error.INVALID_REQUEST.setDescription(message))
    }

    @Throws(MarshalException::class, XMLSignatureException::class)
    fun validate(keySelector: KeySelector?) {
        val maxClockSkew = getMaxClockSkew()
        val nbfClockSkew = now.toInstant().plusSeconds(maxClockSkew)
        val noaClockSkew = now.toInstant().minusSeconds(maxClockSkew)
        val message: String
        // validate issuer
        if (issuer.isNullOrEmpty()) {
            message = "Invalid SAML token: Issuer is empty"
            throw OAuthException(OAuth2Error.INVALID_REQUEST.setDescription(message)).also { log.warn(message) }
        }

        // validate NameID
        if (nameID.isNullOrEmpty()) {
            message = "Invalid SAML token: NameID is empty"
            throw OAuthException(OAuth2Error.INVALID_REQUEST.setDescription(message)).also { log.warn(message) }
        }

        // validate NotBefore
        if (dateNotBefore != null && nbfClockSkew.isBefore(dateNotBefore!!.toInstant())) {
            message = "Invalid SAML token: condition nbf: $dateNotBefore, is before: $nbfClockSkew"
            throw OAuthException(
                OAuth2Error.INVALID_REQUEST.setDescription(message),
            ).also { log.warn(message) }
        }
        // validate NotOnOrAfter
        val expiry = notOnOrAfter ?: reject("Missing expiration")
        if (!noaClockSkew.isBefore(expiry.toInstant())) {
            message = "Invalid SAML token: condition notOnOrAfter: $notOnOrAfter, is not on or after: $noaClockSkew"
            throw OAuthException(
                OAuth2Error.INVALID_REQUEST.setDescription(message).also { log.warn(message) },
            )
        }

        val assertionId = id?.takeIf(ASSERTION_ID::matches) ?: reject("Invalid assertion ID")
        val signatureNode = assertion.children("Signature", XMLSignature.XMLNS).singleOrNull() ?: reject("Expected one assertion signature")
        val valContext = DOMValidateContext(keySelector, signatureNode)
        valContext.uriDereferencer = SecureXml.sameDocumentUriDereferencer()
        if (SUPPORT_RSA_SHA1) {
            valContext.setProperty("org.jcp.xml.dsig.secureValidation", false)
        }

        valContext.setIdAttributeNS(assertion, null, "ID")
        val factory = XMLSignatureFactory.getInstance("DOM")
        val signature = factory.unmarshalXMLSignature(valContext)
        val reference = signature.signedInfo.references.singleOrNull() ?: reject("Expected one signature reference")
        if (reference.uri?.startsWith("#") != true) reject("Signature contains a non-local reference")
        if (reference.uri != "#$assertionId") reject("Signature does not reference the assertion")
        val transforms = reference.transforms.map { it.algorithm }
        if (transforms != listOf(Transform.ENVELOPED, CanonicalizationMethod.EXCLUSIVE) &&
            transforms != listOf(Transform.ENVELOPED, CanonicalizationMethod.INCLUSIVE) &&
            transforms != listOf(Transform.ENVELOPED)
        ) {
            reject("Unsupported assertion signature transforms")
        }
        if (reference.digestMethod.algorithm !in SUPPORTED_DIGESTS) reject("Unsupported assertion digest algorithm")
        if (!signature.validate(valContext)) {
            if (!signature.signatureValue.validate(valContext)) {
                message = "Invalid SAML token: Signature validation failed"
                throw OAuthException(
                    OAuth2Error.INVALID_REQUEST.setDescription(message),
                ).also { log.warn(message) }
            }
            for (ref in signature.signedInfo.references) {
                if (!(ref as Reference).validate(valContext)) {
                    message = "Invalid SAML token: Signature validation failed on reference ${ref.uri}"
                    throw OAuthException(
                        OAuth2Error.INVALID_REQUEST.setDescription(message),
                    ).also { log.warn(message) }
                }
            }
            message = "Invalid SAML token: validation failed"
            throw OAuthException(OAuth2Error.INVALID_REQUEST.setDescription(message)).also { log.warn(message) }
        }
        message = "SAML validation is OK for issuer: $issuer"
        log.info(message)
    }

    fun expiresIn(): Long =
        if (notOnOrAfter != null) {
            ChronoUnit.SECONDS.between(now, notOnOrAfter)
        } else {
            -1
        }

    private fun setId(id: String) {
        this.id = id
    }

    fun setDuration(duration: Long) {
        issueInstant = now
        dateNotBefore = issueInstant
        notOnOrAfter = issueInstant!!.plusSeconds(duration)
    }

    override fun toString(): String =
        "Issuer: " + issuer + " nameID: " + nameID + " notBefore: " + dateNotBefore + " notOnOrAfter: " + notOnOrAfter +
            " ConsumerId: " + consumerId + " IdentType: " + identType + " Authlevel: " + authenticationLevel

    override fun getMaxClockSkew(): Long = clockSkew

    override fun setMaxClockSkew(maxClockSkewSeconds: Long?) {
        if (maxClockSkewSeconds != null) clockSkew = maxClockSkewSeconds
    }

    @Throws(Exception::class)
    fun getSignedSaml(keyStoreReader: KeyStoreReader): String =
        try {
            val samlToken = getUnsignedSaml(this)
            val docBuilder = SecureXml.documentBuilder()
            val doc = docBuilder.parse(InputSource(StringReader(samlToken)))
            doc.documentElement.normalize()
            val assertionNode = doc.firstChild
            val nextSibling = assertionNode.firstChild.nextSibling

            // SignedInfo
            val signFac = XMLSignatureFactory.getInstance("DOM")
            val tList: MutableList<Transform> = ArrayList()
            tList.add(signFac.newTransform(Transform.ENVELOPED, null as TransformParameterSpec?))
            tList.add(signFac.newTransform(CanonicalizationMethod.EXCLUSIVE, null as TransformParameterSpec?))
            val ref = signFac.newReference("#$id", signFac.newDigestMethod(DigestMethod.SHA1, null), tList, null, null)
            val si =
                signFac.newSignedInfo(
                    signFac.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE, null as C14NMethodParameterSpec?),
                    signFac.newSignatureMethod(SignatureMethod.RSA_SHA1, null),
                    listOf(ref),
                )
            val cert: X509Certificate? = keyStoreReader.signingCertificate
            if (cert == null) {
                log.error("Failed to find signing certificate in keystore")
                throw IllegalArgumentException("Failed to find signing certificate in keystore")
            }
            val privateKey: PrivateKey? = keyStoreReader.getPrivateKey()
            if (privateKey == null) {
                log.error("Failed to find PrivateKey in keystore")
                throw IllegalArgumentException("Failed to find PrivateKey in keystore")
            }
            val kiFac = signFac.keyInfoFactory
            val x509IssuerSerial = kiFac.newX509IssuerSerial(cert.getIssuerX500Principal().name, cert.serialNumber)
            val dList: MutableList<Any?> = ArrayList()
            dList.add(cert)
            dList.add(x509IssuerSerial)
            val x509data = kiFac.newX509Data(dList)
            val kiList: MutableList<XMLStructure> = ArrayList()
            kiList.add(x509data)
            val ki = kiFac.newKeyInfo(kiList)

            // Signature
            val signature = signFac.newXMLSignature(si, ki)
            val context = DOMSignContext(privateKey, assertionNode, nextSibling)
            context.setIdAttributeNS(assertionNode as Element, null, "ID")
            signature.sign(context)

            // Transform to XML
            val transformer = SecureXml.transformerFactory().newTransformer()
            transformer.setOutputProperty("omit-xml-declaration", "yes")
            val source = DOMSource(doc)
            val result = StreamResult(StringWriter())
            transformer.transform(source, result)
            result.writer.toString()
        } catch (e: Exception) {
            log.error("Error: " + e.message, e)
            throw Exception("Error: " + e.message, e)
        }

    companion object {
        private const val SAML_NAMESPACE = "urn:oasis:names:tc:SAML:2.0:assertion"
        private val ASSERTION_ID = Regex("[A-Za-z0-9_.-]+")
        private var clockSkew = 60L
        private const val SUPPORT_RSA_SHA1 = true
        private val SUPPORTED_DIGESTS = setOf(DigestMethod.SHA1, DigestMethod.SHA256, DigestMethod.SHA384, DigestMethod.SHA512)
    }
}
