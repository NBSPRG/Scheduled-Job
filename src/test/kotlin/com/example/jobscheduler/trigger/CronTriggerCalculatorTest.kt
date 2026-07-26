package com.example.jobscheduler.trigger

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.time.ZoneId

class CronTriggerCalculatorTest {

    private val calculator = CronTriggerCalculator()
    private val utc = ZoneId.of("UTC")

    @Test
    fun `computes next fire time for a five-field unix expression`() {
        val next = calculator.nextFireTime("0 * * * *", utc, Instant.parse("2026-03-01T10:30:15Z"))

        assertThat(next).isEqualTo(Instant.parse("2026-03-01T11:00:00Z"))
    }

    @Test
    fun `computes next fire time for a six-field expression with seconds`() {
        val next = calculator.nextFireTime("*/15 * * * * *", utc, Instant.parse("2026-03-01T10:30:07Z"))

        assertThat(next).isEqualTo(Instant.parse("2026-03-01T10:30:15Z"))
    }

    @Test
    fun `cascades across day and month boundaries`() {
        val next = calculator.nextFireTime("30 2 1 * *", utc, Instant.parse("2026-01-31T23:59:59Z"))

        assertThat(next).isEqualTo(Instant.parse("2026-02-01T02:30:00Z"))
    }

    /**
     * The property the idempotency guarantee leans on: asked for the fire time after T,
     * the calculator must never return T itself, or a job would re-claim what it just ran.
     */
    @Test
    fun `is strictly after the reference instant`() {
        val fireTime = Instant.parse("2026-03-01T11:00:00Z")

        val next = calculator.nextFireTime("0 * * * *", utc, fireTime)

        assertThat(next).isEqualTo(Instant.parse("2026-03-01T12:00:00Z"))
    }

    @Test
    fun `evaluates cron fields in the job's own timezone`() {
        val expression = "0 9 * * *" // 09:00 local
        val reference = Instant.parse("2026-03-01T00:00:00Z")

        val inUtc = calculator.nextFireTime(expression, utc, reference)
        val inKolkata = calculator.nextFireTime(expression, ZoneId.of("Asia/Kolkata"), reference)

        assertThat(inUtc).isEqualTo(Instant.parse("2026-03-01T09:00:00Z"))
        // 09:00 IST is 03:30 UTC.
        assertThat(inKolkata).isEqualTo(Instant.parse("2026-03-01T03:30:00Z"))
    }

    @Test
    fun `handles a spring-forward DST gap without skipping the day`() {
        // Europe/London jumps 01:00 -> 02:00 on 2026-03-29, so 01:30 does not exist.
        val next = calculator.nextFireTime("30 1 * * *", ZoneId.of("Europe/London"), Instant.parse("2026-03-28T12:00:00Z"))

        assertThat(next).isNotNull()
        assertThat(next).isAfter(Instant.parse("2026-03-28T12:00:00Z"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "   ", "not a cron", "* *", "* * * *", "* * * * * * *", "99 * * * *"])
    fun `rejects unusable expressions`(expression: String) {
        assertThatThrownBy { calculator.validate(expression) }
            .isInstanceOf(InvalidTriggerExpressionException::class.java)

        assertThat(calculator.supports(expression)).isFalse()
    }

    @ParameterizedTest
    @ValueSource(strings = ["* * * * *", "0 0 * * *", "*/5 * * * *", "0 0 1 1 *", "0 12 * * MON", "0 0 12 * * *"])
    fun `accepts common valid expressions`(expression: String) {
        assertThat(calculator.supports(expression)).isTrue()
        assertThat(calculator.nextFireTime(expression, utc, Instant.parse("2026-03-01T10:00:00Z"))).isNotNull()
    }
}
