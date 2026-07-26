package com.example.jobscheduler.execution

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration

class ExponentialBackoffWithJitterTest {

    private fun policy(
        base: Long = 100,
        max: Long = 2_000,
        jitter: Long = 0,
        random: (Long) -> Long = { 0 },
    ) = ExponentialBackoffWithJitter(
        baseDelay = Duration.ofMillis(base),
        maxDelay = Duration.ofMillis(max),
        jitter = Duration.ofMillis(jitter),
        randomBelow = random,
    )

    @Test
    fun `doubles the delay for each failed attempt`() {
        val backoff = policy()

        assertThat(backoff.delayAfter(0)).isEqualTo(Duration.ofMillis(100))
        assertThat(backoff.delayAfter(1)).isEqualTo(Duration.ofMillis(200))
        assertThat(backoff.delayAfter(2)).isEqualTo(Duration.ofMillis(400))
        assertThat(backoff.delayAfter(3)).isEqualTo(Duration.ofMillis(800))
    }

    @Test
    fun `clamps at the configured maximum`() {
        val backoff = policy(base = 100, max = 500)

        assertThat(backoff.delayAfter(3)).isEqualTo(Duration.ofMillis(500))
        assertThat(backoff.delayAfter(30)).isEqualTo(Duration.ofMillis(500))
    }

    @Test
    fun `adds jitter on top of the clamped delay`() {
        // Deterministic "random": always the top of the range.
        val backoff = policy(base = 100, max = 500, jitter = 50, random = { bound -> bound - 1 })

        assertThat(backoff.delayAfter(0)).isEqualTo(Duration.ofMillis(149))
        assertThat(backoff.delayAfter(9)).isEqualTo(Duration.ofMillis(549))
    }

    @Test
    fun `asks the random source only for the jitter window`() {
        val requestedBounds = mutableListOf<Long>()
        val backoff = policy(jitter = 250, random = { bound -> requestedBounds.add(bound); 0 })

        backoff.delayAfter(0)
        backoff.delayAfter(5)

        assertThat(requestedBounds).containsExactly(250L, 250L)
    }

    /**
     * A very large attempt index must not wrap around into a tiny (or negative) delay —
     * that would turn the backoff into a hot loop against a downstream that is already down.
     */
    @Test
    fun `does not overflow for absurd attempt counts`() {
        val backoff = policy(base = 1_000, max = 60_000)

        assertThat(backoff.delayAfter(62)).isEqualTo(Duration.ofMillis(60_000))
        assertThat(backoff.delayAfter(Int.MAX_VALUE)).isEqualTo(Duration.ofMillis(60_000))
    }

    @Test
    fun `rejects a negative attempt index`() {
        assertThatThrownBy { policy().delayAfter(-1) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `rejects a maximum below the base delay`() {
        assertThatThrownBy { policy(base = 1_000, max = 500) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
