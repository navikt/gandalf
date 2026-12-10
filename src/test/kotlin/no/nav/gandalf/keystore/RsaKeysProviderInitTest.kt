package no.nav.gandalf.keystore

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import no.nav.gandalf.repository.RsaKeysRepository
import no.nav.gandalf.service.RsaKeysProvider
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest
@ActiveProfiles("test")
class RsaKeysProviderInitTest {
    @Autowired
    private lateinit var repository: RsaKeysRepository

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Test
    fun `concurrent requests on an empty key table create the keys once`() {
        repository.setKeyRotationTimeSeconds(RsaKeysRepository.DEFAULT_KEY_ROTATION)
        jdbcTemplate.update("DELETE FROM RSAKEYS")
        val provider = RsaKeysProvider(repository)

        val threads = 16
        val start = CountDownLatch(1)
        val keyIds = Collections.synchronizedList(mutableListOf<String>())
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())
        val pool = Executors.newFixedThreadPool(threads)
        repeat(threads) {
            pool.submit {
                start.await()
                runCatching { keyIds.add(provider.currentRSAKey.keyID) }.onFailure { failures.add(it) }
            }
        }
        start.countDown()
        pool.shutdown()
        withClue("all requests finished within the timeout") { pool.awaitTermination(1, TimeUnit.MINUTES) shouldBe true }

        withClue("failures: ${failures.map { it.toString().take(200) }}") { failures.shouldBeEmpty() }
        keyIds shouldHaveSize threads
        keyIds.toSet() shouldHaveSize 1
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM RSAKEYS", Int::class.java) shouldBe 1
    }
}
