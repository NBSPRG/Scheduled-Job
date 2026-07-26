package com.example.jobscheduler.execution

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AttemptTimeoutExecutorTest {

    private val pool = Executors.newFixedThreadPool(2)
    private val executor = AttemptTimeoutExecutor(pool)

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
    }

    @Test
    fun `returns the value produced by the work`() {
        val result = executor.callWithTimeout(Duration.ofSeconds(2), Callable { "done" })

        assertThat(result).isEqualTo("done")
    }

    @Test
    fun `fails with a timeout once the deadline passes`() {
        assertThatThrownBy {
            executor.callWithTimeout(Duration.ofMillis(100), Callable { Thread.sleep(5_000) })
        }
            .isInstanceOf(JobTimeoutException::class.java)
            .hasMessageContaining("timeout")
    }

    @Test
    fun `interrupts the work it abandoned so the thread is not leaked`() {
        val started = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val observed = CountDownLatch(1)

        assertThatThrownBy {
            executor.callWithTimeout(
                Duration.ofMillis(100),
                Callable {
                    started.countDown()
                    try {
                        Thread.sleep(10_000)
                    } catch (e: InterruptedException) {
                        interrupted.set(true)
                        observed.countDown()
                    }
                },
            )
        }.isInstanceOf(JobTimeoutException::class.java)

        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue()
        assertThat(observed.await(2, TimeUnit.SECONDS)).isTrue()
        assertThat(interrupted).isTrue
    }

    /**
     * The unwrapping matters: without it, every failed job would be recorded as
     * "ExecutionException" and the actual cause would be lost from run history.
     */
    @Test
    fun `unwraps the cause instead of reporting an ExecutionException`() {
        assertThatThrownBy {
            executor.callWithTimeout(Duration.ofSeconds(2), Callable { throw IllegalStateException("real cause") })
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("real cause")
    }
}
