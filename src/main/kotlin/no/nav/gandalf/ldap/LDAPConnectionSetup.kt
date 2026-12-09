package no.nav.gandalf.ldap

import com.unboundid.ldap.sdk.LDAPConnection
import com.unboundid.ldap.sdk.LDAPConnectionOptions
import com.unboundid.ldap.sdk.LDAPConnectionPool
import com.unboundid.ldap.sdk.LDAPException
import com.unboundid.util.ssl.SSLUtil
import com.unboundid.util.ssl.TrustAllTrustManager
import mu.KotlinLogging
import no.nav.gandalf.config.LdapConfig
import org.springframework.stereotype.Component
import java.time.Duration

private val log = KotlinLogging.logger { }

/**
 * Owns the LDAP connection pool. If LDAP cannot be reached when the pool is first needed, the pool is
 * created on a later request instead of staying down until the pod restarts. Attempts are spaced by
 * [retryInterval] so that an outage does not turn every request into a connect timeout. Once created,
 * the pool replaces broken connections itself.
 */
@Component
class LDAPConnectionSetup(
    val ldapConfig: LdapConfig,
) : AutoCloseable {
    private val connectOptions =
        LDAPConnectionOptions().apply {
            connectTimeoutMillis = ldapConfig.timeout
        }

    private val lock = Any()

    @Volatile
    private var ldapConnectionPool: LDAPConnectionPool? = null

    @Volatile
    private var lastAttemptNanos: Long? = null

    internal var retryInterval: Duration = DEFAULT_RETRY_INTERVAL

    init {
        connect()
    }

    val connectionOk: Boolean get() = currentPool() != null

    val pool: LDAPConnectionPool get() = currentPool() ?: throw IllegalStateException("LDAP connection not established")

    val testUsername = ldapConfig.srvTestUsername

    val testPassword = ldapConfig.srvTestPassword

    private fun currentPool(): LDAPConnectionPool? = ldapConnectionPool ?: connectIfDue()

    private fun connectIfDue(): LDAPConnectionPool? {
        val last = lastAttemptNanos
        return if (last == null || System.nanoTime() - last >= retryInterval.toNanos()) connect() else null
    }

    private fun connect(): LDAPConnectionPool? =
        synchronized(lock) {
            ldapConnectionPool?.let { return it }
            lastAttemptNanos = System.nanoTime()
            try {
                val connection = LDAPConnection(SSLUtil(TrustAllTrustManager()).createSSLSocketFactory(), connectOptions)
                try {
                    connection.connect(ldapConfig.url, ldapConfig.port)
                    LDAPConnectionPool(connection, NUM_CONNECTIONS).also {
                        ldapConnectionPool = it
                        log.info { "Successfully connected to $ldapConfig" }
                    }
                } catch (e: LDAPException) {
                    connection.close()
                    throw e
                }
            } catch (e: LDAPException) {
                log.error { "LDAP operations against $ldapConfig will fail until the connection succeeds, next attempt in $retryInterval - $e" }
                null
            }
        }

    override fun close() {
        log.debug { "Closing ldap connection $ldapConfig" }
        synchronized(lock) {
            ldapConnectionPool?.close()
            ldapConnectionPool = null
        }
    }

    companion object {
        const val NUM_CONNECTIONS = 30
        val DEFAULT_RETRY_INTERVAL: Duration = Duration.ofSeconds(30)
    }
}
