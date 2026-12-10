package no.nav.gandalf.config

import com.zaxxer.hikari.HikariDataSource
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.core.io.FileSystemResource

class DataSourceRemoteConfigurationTest {
    @Test
    fun `remote datasource uses the hikari settings from application yml`() {
        ApplicationContextRunner()
            // the test classpath has its own application.yml, so read the one that is deployed
            .withInitializer { context ->
                YamlPropertySourceLoader()
                    .load("main application.yml", FileSystemResource("src/main/resources/application.yml"))
                    .forEach { context.environment.propertySources.addLast(it) }
            }.withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration::class.java))
            .withUserConfiguration(DataSourceRemoteConfiguration::class.java)
            .withPropertyValues(
                "spring.profiles.active=remote",
                "spring.datasource.url=jdbc:oracle:thin:@localhost:1521/test",
                "spring.datasource.username=user",
                "spring.datasource.password=secret",
            ).run { context ->
                val dataSource = context.getBean(HikariDataSource::class.java)
                dataSource.jdbcUrl shouldBe "jdbc:oracle:thin:@localhost:1521/test"
                dataSource.username shouldBe "user"
                dataSource.maximumPoolSize shouldBe 15
                dataSource.connectionTimeout shouldBe 30_000
                dataSource.idleTimeout shouldBe 600_000
                dataSource.maxLifetime shouldBe 1_800_000
            }
    }
}
