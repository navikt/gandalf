package no.nav.gandalf.ldap

import com.unboundid.ldap.sdk.LDAPException
import no.nav.gandalf.config.LdapConfig
import no.nav.gandalf.metric.ApplicationMetric
import no.nav.gandalf.model.User
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.boot.test.context.SpringBootTest
import java.net.ServerSocket
import java.time.Duration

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
    fun `UnAuthorized User`() {
        val ldap =
            LDAPAuthentication(
                LDAPConnectionSetup(ldapConfig = ldapConfig),
            )
        val unauthorized = User("srvPDS", "password")
        val before = ApplicationMetric.ldapUnavailable.count()
        assertThrows<LDAPException> { ldap.result(user = unauthorized) }
        assert(ApplicationMetric.ldapUnavailable.count() == before) { "invalid credentials must not count as LDAP unavailable" }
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
