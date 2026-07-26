package com.example.jobscheduler.command

import com.fasterxml.jackson.databind.JsonNode
import java.time.Instant
import java.util.UUID

/**
 * Command pattern: the unit of work a job performs, decoupled from *when* it performs it.
 *
 * The scheduler core knows nothing about HTTP calls, queues or reports — it only knows
 * how to hand a [JobExecutionContext] to a [JobCommand]. New job types are a new bean,
 * not a change to the poller.
 */
interface JobCommand {

    /** Value matched against `payload.type`. */
    val type: String

    /**
     * Performs the work. Must throw to signal failure — the return value is only a
     * human-readable note for logs.
     *
     * Implementations should honour thread interruption, since that is how the timeout
     * wrapper asks a long-running attempt to stop.
     */
    fun execute(context: JobExecutionContext): String?
}

data class JobExecutionContext(
    val jobId: UUID,
    val jobName: String,
    val runId: UUID,
    val attempt: Int,
    val scheduledFor: Instant,
    val payload: JsonNode,
) {
    fun stringParam(name: String): String? = payload.get(name)?.takeUnless { it.isNull }?.asText()

    fun longParam(name: String, default: Long): Long = payload.get(name)?.takeIf { it.isNumber }?.asLong() ?: default

    fun intParam(name: String, default: Int): Int = payload.get(name)?.takeIf { it.isNumber }?.asInt() ?: default
}

class UnknownJobTypeException(type: String, known: Collection<String>) :
    IllegalArgumentException("Unknown job type '$type'. Known types: ${known.sorted()}")
