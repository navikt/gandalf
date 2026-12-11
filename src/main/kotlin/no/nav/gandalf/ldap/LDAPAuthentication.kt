package no.nav.gandalf.ldap

import com.unboundid.ldap.sdk.LDAPException
import com.unboundid.ldap.sdk.ResultCode
import mu.KotlinLogging
import no.nav.gandalf.metric.ApplicationMetric
import no.nav.gandalf.model.User
import org.springframework.stereotype.Component

private val log = KotlinLogging.logger { }

private const val ATTRIBUTE_NAME = "cn"

@Component
class LDAPAuthentication(
    val ldap: LDAPConnectionSetup,
) {
    var ldapException: LDAPException? = null

    fun result(user: User) =
        when {
            !ldap.connectionOk -> {
                ApplicationMetric.ldapUnavailable.increment()
                throw LDAPException(ResultCode.CONNECT_ERROR, "Cannot authenticate, connection to LDAP is down")
                    .also { log.error { "Cannot authenticate, connection to ldap is down" } }
            }
            else -> {
                try {
                    resolveDNs(user.username)
                        .fold(false) { acc, dn ->
                            acc ||
                                authenticated(
                                    dn,
                                    user.password,
                                    acc,
                                )
                        }.also { success ->
                            if (!success) {
                                val resultCode = ldapException?.resultCode
                                if (resultCode?.let(ResultCode::isConnectionUsable) == false) {
                                    ApplicationMetric.ldapUnavailable.increment()
                                }
                                log.warn { "LDAP bind failed: $resultCode" }
                                throw LDAPException(resultCode ?: ResultCode.INVALID_CREDENTIALS, "LDAP bind failed: $resultCode")
                            }
                        }
                } catch (t: Throwable) {
                    throw t
                }
            }
        }

    private fun resolveDNs(user: String): List<String> =
        user.let { username ->
            val dnPrefix = "$ATTRIBUTE_NAME=$username"
            val dnPostfix = ldap.ldapConfig.base
            val srvAccounts = listOf("OU=ApplAccounts,OU=ServiceAccounts", "OU=ServiceAccounts")
            srvAccounts.map { srvAccount -> "$dnPrefix,$srvAccount,$dnPostfix" }
        }

    private fun authenticated(
        dn: String,
        pwd: String,
        alreadyAuthenticated: Boolean,
    ) = when {
        alreadyAuthenticated -> true
        else ->
            try {
                (ldap.pool.bind(dn, pwd).resultCode == ResultCode.SUCCESS)
            } catch (e: LDAPException) {
                ldapException = e
                false
            }
    }
}
