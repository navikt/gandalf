package no.nav.gandalf.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

@Component
@ConfigurationProperties(prefix = "application.oidc-exchange")
class OidcExchangePolicy {
    var rules: List<Rule> = emptyList()

    fun permits(
        caller: String?,
        issuer: String?,
        audiences: List<String>,
    ): Boolean =
        !caller.isNullOrBlank() &&
            !issuer.isNullOrBlank() &&
            rules.any { it.matches(caller, issuer, audiences) }

    data class Rule(
        val caller: String,
        val issuer: String,
        val audience: String,
    ) {
        init {
            require(caller.isNotBlank() && issuer.isNotBlank() && audience.isNotBlank() && "*" !in audience) {
                "OIDC exchange rules require a caller, issuer and exact audience"
            }
        }

        fun matches(
            caller: String,
            issuer: String,
            audiences: List<String>,
        ): Boolean =
            this.caller.equals(caller, ignoreCase = true) &&
                this.issuer.trimEnd('/') == issuer.trimEnd('/') &&
                audience in audiences
    }
}

class OidcExchangeDeniedException : RuntimeException("JWT-to-SAML exchange is not allowed for this caller, issuer and audience")
