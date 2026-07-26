package com.example.jobscheduler.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * All scheduler tuning lives here so behaviour is configurable per deployment
 * (and per test) without touching code.
 */
@ConfigurationProperties(prefix = "scheduler")
data class SchedulerProperties(
    val pollerEnabled: Boolean = true,
    val pollIntervalMs: Long = 5_000,
    val batchSize: Int = 50,
    val workerPoolSize: Int = 8,
    val workerQueueCapacity: Int = 200,
    val missedRunPolicy: MissedRunPolicy = MissedRunPolicy.SKIP,
    /** Blank means "derive from hostname" — see [SchedulerConfig.instanceId]. */
    val instanceId: String = "",
    val retry: RetryProperties = RetryProperties(),
) {
    data class RetryProperties(
        val baseDelayMs: Long = 500,
        val maxDelayMs: Long = 30_000,
        val jitterMs: Long = 250,
    )
}

/**
 * What to do about fire times that elapsed while no node was running.
 *
 * [SKIP] resumes from the next tick after now — a job that fires hourly does not
 * replay 12 hours of missed ticks after a night of downtime.
 * [CATCH_UP] walks the cron forward one tick at a time, so every missed fire time
 * eventually gets a run row. Correct for "must run N times a day" semantics,
 * dangerous for anything that talks to a rate-limited downstream.
 */
enum class MissedRunPolicy {
    SKIP,
    CATCH_UP,
}
