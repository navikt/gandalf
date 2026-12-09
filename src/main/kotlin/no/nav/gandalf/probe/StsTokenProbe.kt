package no.nav.gandalf.probe

import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import java.util.Base64
import javax.net.ssl.SSLParameters
import kotlin.system.exitProcess

internal typealias FormPost = (endpoint: String, fields: Map<String, String>) -> String

internal object StsTokenProbe {
    private const val DEFAULT_BASE_URL = "https://security-token-service.nais.preprod.local/rest/v1/sts/"
    private val base = baseUri(System.getenv("STS_PROBE_BASE_URL"))
    private val timeout = Duration.ofSeconds(10)
    private val mapper = ObjectMapper()
    private const val ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token"
    private const val SAML_TOKEN = "urn:ietf:params:oauth:token-type:saml2"

    fun run() {
        val authorization =
            basicAuthorization(System.getenv("STS_PROBE_USERNAME"), System.getenv("STS_PROBE_PASSWORD"))
                ?: run {
                    System.err.println("STS token probe: missing or invalid credentials configuration")
                    exitProcess(1)
                }

        val tls = SSLParameters().apply { protocols = arrayOf("TLSv1.3", "TLSv1.2") }
        HttpClient
            .newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .sslParameters(tls)
            .build()
            .use { client ->
                verify { endpoint, fields ->
                    val body = fields.entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, UTF_8)}" }
                    val request =
                        HttpRequest
                            .newBuilder(base.resolve(endpoint))
                            .timeout(timeout)
                            .header("Authorization", authorization)
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build()
                    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
                    val status = response.statusCode()
                    if (status != 200) throw UnexpectedStatus(status)
                    response.body()
                }?.let {
                    System.err.println("STS token probe: $it")
                    exitProcess(1)
                }
            }
        println("STS token probe: OIDC to SAML to OIDC succeeded")
    }

    internal fun baseUri(configured: String?): URI = URI.create(configured?.takeIf { it.isNotBlank() }?.let { if (it.endsWith("/")) it else "$it/" } ?: DEFAULT_BASE_URL)

    internal fun basicAuthorization(
        username: String?,
        password: String?,
    ): String? {
        if (username.isNullOrBlank() || ':' in username || password.isNullOrBlank()) return null
        return "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(UTF_8))
    }

    internal fun verify(post: FormPost): String? {
        var stage = "issue OIDC"
        return try {
            val oidc = token(post("token", mapOf("grant_type" to "client_credentials", "scope" to "openid")))
            stage = "exchange OIDC to SAML"
            val saml = exchange(post, oidc, ACCESS_TOKEN, SAML_TOKEN)
            stage = "exchange SAML to OIDC"
            val standardBase64 = Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(saml))
            exchange(post, standardBase64, SAML_TOKEN, ACCESS_TOKEN)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            "$stage failed (interrupted)"
        } catch (e: UnexpectedStatus) {
            "$stage failed (HTTP ${e.status})"
        } catch (e: Exception) {
            "$stage failed (${e.javaClass.simpleName})"
        }
    }

    internal class UnexpectedStatus(
        val status: Int,
    ) : RuntimeException()

    private fun exchange(
        post: FormPost,
        token: String,
        sourceType: String,
        targetType: String,
    ): String =
        token(
            post(
                "token/exchange",
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:token-exchange",
                    "subject_token" to token,
                    "subject_token_type" to sourceType,
                    "requested_token_type" to targetType,
                ),
            ),
            targetType,
        )

    private fun token(
        body: String,
        expectedType: String? = null,
    ): String {
        val response = mapper.readTree(body)
        check(expectedType == null || response.path("issued_token_type").asString() == expectedType)
        val token = response.path("access_token")
        check(token.isString && token.asString().isNotBlank())
        return token.asString()
    }
}
