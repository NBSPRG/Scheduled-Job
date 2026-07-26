package com.example.jobscheduler

import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Base for tests that need a real Postgres.
 *
 * Postgres specifically, not H2: `ON CONFLICT DO NOTHING`, partial indexes and
 * `usingDbTime()` are the mechanisms under test, and an in-memory substitute would
 * verify a different system than the one that ships.
 *
 * The container is a JVM-wide singleton started on first access — one container for the
 * whole suite instead of one per test class. Schema comes from the real Flyway migrations,
 * so the migrations are exercised on every test run.
 */
abstract class AbstractIntegrationTest {

    @Autowired
    protected lateinit var jdbcTemplate: JdbcTemplate

    /** Each test starts from an empty schedule, with ShedLock rows left intact for the poller. */
    @BeforeEach
    fun resetDatabase() {
        jdbcTemplate.execute("TRUNCATE TABLE job_runs, jobs")
        // Release all ShedLock locks so the poller can re-acquire immediately, but do NOT
        // truncate: ShedLock with usingDbTime() relies on the row existing for its
        // UPDATE-based lock acquisition after the first insert.
        jdbcTemplate.execute("UPDATE shedlock SET lock_until = NOW() - INTERVAL '1 second'")
    }

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> =
            PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"))
                .withDatabaseName("scheduler")
                .withUsername("scheduler")
                .withPassword("scheduler")
                .also { it.start() }

        @JvmStatic
        @DynamicPropertySource
        fun datasourceProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }
}
