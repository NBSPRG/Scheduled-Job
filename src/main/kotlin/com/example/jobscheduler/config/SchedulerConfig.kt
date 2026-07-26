package com.example.jobscheduler.config

import com.example.jobscheduler.execution.BackoffPolicy
import com.example.jobscheduler.execution.ExponentialBackoffWithJitter
import net.javacrumbs.shedlock.core.LockProvider
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import java.net.InetAddress
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Configuration
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT30S")
class SchedulerConfig(private val properties: SchedulerProperties) {

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * `usingDbTime()` is the important part: ShedLock then compares lock_until against
     * Postgres' clock instead of each JVM's clock, which removes container clock skew
     * from the correctness argument entirely.
     */
    @Bean
    fun lockProvider(jdbcTemplate: JdbcTemplate): LockProvider =
        JdbcTemplateLockProvider(
            JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(jdbcTemplate)
                .withTableName("shedlock")
                .usingDbTime()
                .build(),
        )

    /** Injected everywhere instead of `Instant.now()` so tests can pin time. */
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun backoffPolicy(): BackoffPolicy = ExponentialBackoffWithJitter(
        baseDelay = Duration.ofMillis(properties.retry.baseDelayMs),
        maxDelay = Duration.ofMillis(properties.retry.maxDelayMs),
        jitter = Duration.ofMillis(properties.retry.jitterMs),
    )

    /**
     * Identifies this replica in `job_runs.executed_by`. Without it the multi-container
     * demo has nothing to point at.
     */
    @Bean
    fun instanceId(): String {
        val configured = properties.instanceId.trim()
        if (configured.isNotEmpty()) return configured
        val host = runCatching { InetAddress.getLocalHost().hostName }.getOrNull()
        return host ?: "node-${UUID.randomUUID().toString().take(8)}"
    }

    /**
     * Jobs run here, never on the poll thread. Bounded queue + CallerRunsPolicy means
     * a backlog degrades into slower polling rather than unbounded memory growth.
     */
    @Bean(destroyMethod = "shutdown")
    fun jobWorkerExecutor(): ExecutorService =
        ThreadPoolExecutor(
            properties.workerPoolSize,
            properties.workerPoolSize,
            0L,
            TimeUnit.MILLISECONDS,
            LinkedBlockingQueue(properties.workerQueueCapacity),
            namedThreadFactory("job-worker"),
            ThreadPoolExecutor.CallerRunsPolicy(),
        ).also { log.info("Job worker pool size={} queue={}", properties.workerPoolSize, properties.workerQueueCapacity) }

    /**
     * A second pool purely so an attempt can be abandoned on timeout. Cancelling a
     * Future only interrupts the thread it runs on, so that thread must not be the
     * one tracking the deadline.
     */
    @Bean(destroyMethod = "shutdown")
    fun jobAttemptExecutor(): ExecutorService =
        ThreadPoolExecutor(
            properties.workerPoolSize,
            properties.workerPoolSize * 2,
            60L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(properties.workerQueueCapacity),
            namedThreadFactory("job-attempt"),
            ThreadPoolExecutor.CallerRunsPolicy(),
        )

    private fun namedThreadFactory(prefix: String): ThreadFactory {
        val counter = AtomicInteger()
        return ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${counter.incrementAndGet()}").apply { isDaemon = true }
        }
    }
}
