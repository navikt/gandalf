package no.nav.gandalf.ldap

import com.unboundid.ldap.sdk.LDAPException
import com.unboundid.ldap.sdk.ResultCode
import no.nav.gandalf.config.LdapConfig
import no.nav.gandalf.metric.ApplicationMetric
import no.nav.gandalf.model.User
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.boot.test.context.SpringBootTest
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest
class LdapTest {
    private val ldapConfig =
        LdapConfig(
            url = "localhost",
            base = "dc=test,dc=local",
            port = 11389,
            remote = "false",
            timeout = 1_000,
            srvTestPassword = "password",
            srvTestUsername = "srvPDP",
        )

    @Test
    fun `Authenticated User Under OU=ServiceAccounts`() {
        val ldap =
            LDAPAuthentication(
                LDAPConnectionSetup(ldapConfig = ldapConfig),
            )
        val authenticatedUser = User("srvPDP", "password")
        assert(ldap.result(user = authenticatedUser))
    }

    @Test
    fun `Authenticated User Under OU=ApplAccounts,OU=ServiceAccounts`() {
        val ldap =
            LDAPAuthentication(
                LDAPConnectionSetup(ldapConfig = ldapConfig),
            )
        val authenticatedUser = User("srvaltutkanal", "password")
        assert(ldap.result(user = authenticatedUser))
    }

    @Test
    fun `connects once LDAP becomes reachable after startup`() {
        val port = ServerSocket(0).use { it.localPort }
        val setup = LDAPConnectionSetup(ldapConfig = ldapConfig(port))
        assert(!setup.connectionOk)

        InMemoryLdap(port).use { ldapServer ->
            ldapServer.start()
            // the next attempt waits for the retry interval
            assert(!setup.connectionOk)

            setup.retryInterval = Duration.ZERO
            assert(setup.connectionOk)
            assert(LDAPAuthentication(setup).result(user = User("srvPDP", "password")))
            setup.close()
        }
    }

    @Test
    fun `concurrent requests make one connection attempt per retry interval`() {
        val port = ServerSocket(0).use { it.localPort }
        val setup = LDAPConnectionSetup(ldapConfig = ldapConfig(port))
        // a slow failing connect, so requests arriving during the attempt wait on it
        setup.openPool = {
            Thread.sleep(300)
            throw LDAPException(ResultCode.CONNECT_ERROR, "unreachable")
        }
        setup.retryInterval = Duration.ofMillis(200)
        Thread.sleep(250)

        val threads = 16
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        val results = (1..threads).map { pool.submit<Boolean> { start.await().let { setup.connectionOk } } }
        start.countDown()
        results.forEach { assert(!it.get(10, TimeUnit.SECONDS)) }
        pool.shutdown()

        // one attempt at startup and one after the interval, however many requests raced for it
        assert(setup.connectionAttempts.get() == 2) { "attempts: ${setup.connectionAttempts.get()}" }
    }

    @Test
    fun `UnAuthorized User`() {
        val ldap =
            LDAPAuthentication(
                LDAPConnectionSetup(ldapConfig = ldapConfig),
            )
        val unauthorized = User("srvPDS", "password")
        val before = ApplicationMetric.ldapUnavailable.count()
        val e = assertThrows<LDAPException> { ldap.result(user = unauthorized) }
        assert(ApplicationMetric.ldapUnavailable.count() == before) { "invalid credentials must not count as LDAP unavailable" }
        assert(!e.toString().contains("srvPDS", ignoreCase = true) && e.cause == null) { "bind DN leaked: $e" }
    }

    @Test
    fun `counts authentication as LDAP unavailable when LDAP cannot be reached`() {
        val ldap =
            LDAPAuthentication(
                LDAPConnectionSetup(
                    ldapConfig =
                        LdapConfig(
                            url = "localhost",
                            base = "dc=test,dc=local",
                            port = 1,
                            remote = "false",
                            timeout = 1_000,
                            srvTestPassword = "password",
                            srvTestUsername = "srvPDP",
                        ),
                ),
            )
        val before = ApplicationMetric.ldapUnavailable.count()
        assertThrows<LDAPException> { ldap.result(user = User("srvPDP", "password")) }
        assert(ApplicationMetric.ldapUnavailable.count() == before + 1)
    }

    private fun ldapConfig(port: Int) =
        LdapConfig(
            url = "localhost",
            base = "dc=test,dc=local",
            port = port,
            remote = "false",
            timeout = 1_000,
            srvTestPassword = "password",
            srvTestUsername = "srvPDP",
        )
}
