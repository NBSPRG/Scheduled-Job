package com.example.jobscheduler.trigger

import com.cronutils.model.Cron
import com.cronutils.model.CronType
import com.cronutils.model.definition.CronDefinitionBuilder
import com.cronutils.model.time.ExecutionTime
import com.cronutils.parser.CronParser
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Cron-backed [TriggerCalculator] using `cron-utils`.
 *
 * How the next fire time is computed (the library does this, but it is worth being able
 * to describe): each cron field is expanded into the set of values it permits. From the
 * reference instant the algorithm walks forward from the coarsest field to the finest,
 * snapping each field up to its next permitted value and resetting every finer field to
 * its minimum — the same carry behaviour as addition. Day-of-month and day-of-week are
 * the awkward pair, since when both are restricted the standard reads them as a union
 * rather than an intersection.
 *
 * Field count selects the dialect, so both the 5-field UNIX form and the 6-field
 * (seconds-first) Spring form are accepted:
 *   `0 * * * *`      -> UNIX, top of every hour
 *   `0 0 * * * *`    -> Spring, top of every hour
 */
@Component
class CronTriggerCalculator : TriggerCalculator {

    private val unixParser = CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX))
    private val springParser = CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.SPRING53))

    override fun supports(expression: String): Boolean = runCatching { parse(expression) }.isSuccess

    override fun validate(expression: String) {
        parse(expression)
    }

    override fun nextFireTime(expression: String, zone: ZoneId, after: Instant): Instant? {
        val cron = parse(expression)
        val reference = ZonedDateTime.ofInstant(after, zone)
        return ExecutionTime.forCron(cron)
            .nextExecution(reference)
            .map { it.toInstant() }
            .orElse(null)
    }

    private fun parse(expression: String): Cron {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) throw InvalidTriggerExpressionException(expression)
        val parser = when (trimmed.split(WHITESPACE).size) {
            5 -> unixParser
            6 -> springParser
            else -> throw InvalidTriggerExpressionException(expression)
        }
        return try {
            parser.parse(trimmed).also { it.validate() }
        } catch (e: IllegalArgumentException) {
            throw InvalidTriggerExpressionException(expression, e)
        }
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
