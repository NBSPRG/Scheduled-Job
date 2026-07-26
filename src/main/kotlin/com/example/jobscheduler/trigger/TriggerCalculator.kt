package com.example.jobscheduler.trigger

import java.time.Instant
import java.time.ZoneId

/**
 * Strategy for "when does this job fire next?".
 *
 * The scheduler core only ever asks this question, so a fixed-rate or fixed-delay
 * trigger can be added later as another implementation without touching the poller,
 * the claim logic, or the execution pipeline.
 */
interface TriggerCalculator {

    /** True if this strategy understands [expression]. */
    fun supports(expression: String): Boolean

    /**
     * Validates [expression], throwing [InvalidTriggerExpressionException] if unusable.
     * Called on write so a bad expression fails at the API boundary, not at 3am.
     */
    fun validate(expression: String)

    /**
     * The first fire time strictly after [after].
     *
     * Strictly-after matters: it is what stops a job from re-claiming the fire time it
     * has just executed.
     */
    fun nextFireTime(expression: String, zone: ZoneId, after: Instant): Instant?
}

class InvalidTriggerExpressionException(expression: String, cause: Throwable? = null) :
    IllegalArgumentException("Unsupported or invalid cron expression: '$expression'", cause)
