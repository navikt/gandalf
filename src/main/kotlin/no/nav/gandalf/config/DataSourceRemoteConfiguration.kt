package no.nav.gandalf.config

import com.zaxxer.hikari.HikariDataSource
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile

private val log = KotlinLogging.logger { }

@Configuration
@Profile("remote")
class DataSourceRemoteConfiguration(
    @Value("\${spring.datasource.url}")
    val url: String,
    @Value("\${spring.datasource.username}")
    val username: String,
    @Value("\${spring.datasource.password}")
    val password: String,
) {
    // A custom DataSource bean is not configured by Spring Boot, so bind spring.datasource.hikari.* onto it here
    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    fun getDataSource(): HikariDataSource {
        val dataSourceBuilder = DataSourceBuilder.create().type(HikariDataSource::class.java)
        dataSourceBuilder.driverClassName("oracle.jdbc.OracleDriver")
        dataSourceBuilder.url(url)
        dataSourceBuilder.username(username)
        dataSourceBuilder.password(password)
        log.info { "Setting up datasource with Oracle" }
        return dataSourceBuilder.build()
    }
}
