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
import java.util.concurrent.atomic.AtomicInteger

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

    internal val connectionAttempts = AtomicInteger()

    internal var openPool: () -> LDAPConnectionPool = ::openLdapsPool

    init {
        connect(force = true)
    }

    val connectionOk: Boolean get() = currentPool() != null

    val pool: LDAPConnectionPool get() = currentPool() ?: throw IllegalStateException("LDAP connection not established")

    val testUsername = ldapConfig.srvTestUsername

    val testPassword = ldapConfig.srvTestPassword

    private fun currentPool(): LDAPConnectionPool? = ldapConnectionPool ?: connect(force = false)

    private fun retryDue(): Boolean = lastAttemptNanos.let { it == null || System.nanoTime() - it >= retryInterval.toNanos() }

    /**
     * Creates the pool unless it exists. Unless [force] is set, an attempt is made only when the retry interval has
     * passed since the previous attempt ended. The interval is checked again under the lock, so requests that waited
     * for a failed attempt do not start another one straight away. When no attempt is due, the pool is returned if
     * another request has created it in the meantime.
     */
    private fun connect(force: Boolean): LDAPConnectionPool? {
        // the pool is published before lastAttemptNanos, so a request that sees a fresh attempt also sees its pool
        if (!force && !retryDue()) return ldapConnectionPool
        return synchronized(lock) {
            ldapConnectionPool?.let { return it }
            if (!force && !retryDue()) return null
            connectionAttempts.incrementAndGet()
            try {
                openPool().also {
                    ldapConnectionPool = it
                    log.info { "Successfully connected to $ldapConfig" }
                }
            } catch (e: LDAPException) {
                log.error { "LDAP operations against $ldapConfig will fail until the connection succeeds, next attempt in $retryInterval - $e" }
                null
            } finally {
                // measured from the end of the attempt, so a slow failure does not use up the interval
                lastAttemptNanos = System.nanoTime()
            }
        }
    }

    private fun openLdapsPool(): LDAPConnectionPool {
        val connection = LDAPConnection(SSLUtil(TrustAllTrustManager()).createSSLSocketFactory(), connectOptions)
        try {
            connection.connect(ldapConfig.url, ldapConfig.port)
            return LDAPConnectionPool(connection, NUM_CONNECTIONS)
        } catch (e: LDAPException) {
            connection.close()
            throw e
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
