package com.example.jobscheduler.execution

import java.time.Duration

/** How long to wait before retrying an attempt that just failed. */
fun interface BackoffPolicy {
    /**
     * @param failedAttempt zero-based index of the attempt that just failed.
     *                      `0` means the original attempt failed and the first retry is next.
     */
    fun delayAfter(failedAttempt: Int): Duration
}

/**
 * `delay = min(maxDelay, baseDelay * 2^failedAttempt) + random(0, jitter)`
 *
 * The exponential part stops a flapping downstream from being hammered; the jitter stops
 * a fleet of replicas whose jobs failed on the same tick from retrying in lockstep and
 * recreating the thundering herd the backoff was meant to prevent.
 *
 * The random source is injected rather than called statically so the maths is testable.
 */
class ExponentialBackoffWithJitter(
    private val baseDelay: Duration,
    private val maxDelay: Duration,
    private val jitter: Duration,
    private val randomBelow: (Long) -> Long = { bound ->
        if (bound <= 0) 0 else java.util.concurrent.ThreadLocalRandom.current().nextLong(bound)
    },
) : BackoffPolicy {

    init {
        require(!baseDelay.isNegative) { "baseDelay must not be negative" }
        require(maxDelay >= baseDelay) { "maxDelay must be >= baseDelay" }
        require(!jitter.isNegative) { "jitter must not be negative" }
    }

    override fun delayAfter(failedAttempt: Int): Duration {
        require(failedAttempt >= 0) { "failedAttempt must not be negative" }
        // Shifting past 62 overflows a Long, and anything above maxDelay is clamped anyway.
        val exponential = if (failedAttempt >= 62) {
            Long.MAX_VALUE
        } else {
            val multiplier = 1L shl failedAttempt
            val base = baseDelay.toMillis()
            if (base != 0L && multiplier > Long.MAX_VALUE / base) Long.MAX_VALUE else base * multiplier
        }
        val capped = minOf(exponential, maxDelay.toMillis())
        return Duration.ofMillis(capped + randomBelow(jitter.toMillis()))
    }
}
