package com.example.jobscheduler.execution

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Tests the lifecycle contract the template exists to enforce, independent of what the
 * job actually does.
 */
class JobExecutionTemplateTest {

    private val events = mutableListOf<String>()

    private fun request(lastAttempt: Boolean = false) = JobExecutionRequest(
        jobId = UUID.randomUUID(),
        jobName = "test-job",
        payload = "{}",
        runId = UUID.randomUUID(),
        attempt = 0,
        scheduledFor = Instant.parse("2026-03-01T10:00:00Z"),
        timeout = Duration.ofSeconds(5),
        lastAttempt = lastAttempt,
    )

    private inner class RecordingTemplate(
        private val work: () -> String?,
        private val recordingThrows: Boolean = false,
    ) : JobExecutionTemplate() {
        override fun doExecute(request: JobExecutionRequest) = work().also { events += "execute" }
        override fun onStarted(request: JobExecutionRequest) { events += "started" }
        override fun onSucceeded(request: JobExecutionRequest, result: ExecutionResult) {
            events += "succeeded"
            if (recordingThrows) throw IllegalStateException("db down")
        }
        override fun onFailed(request: JobExecutionRequest, result: ExecutionResult) {
            events += "failed"
            if (recordingThrows) throw IllegalStateException("db down")
        }
        override fun onRecordingFailure(request: JobExecutionRequest, result: ExecutionResult, error: Throwable) {
            events += "recording-failure:${error.message}"
        }
    }

    @Test
    fun `records a start before the work and a success after it`() {
        val result = RecordingTemplate({ "done" }).execute(request())

        assertThat(events).containsExactly("started", "execute", "succeeded")
        assertThat(result.succeeded).isTrue()
        assertThat(result.note).isEqualTo("done")
        assertThat(result.error).isNull()
    }

    @Test
    fun `converts a thrown exception into a recorded failure instead of propagating`() {
        val result = RecordingTemplate({ throw IllegalStateException("downstream exploded") }).execute(request())

        assertThat(events).containsExactly("started", "failed")
        assertThat(result.succeeded).isFalse()
        assertThat(result.errorMessage).isEqualTo("IllegalStateException: downstream exploded")
    }

    @Test
    fun `describes an exception with no message rather than rendering null`() {
        val result = RecordingTemplate({ throw RuntimeException() }).execute(request())

        assertThat(result.errorMessage).isEqualTo("RuntimeException: (no message)")
    }

    @Test
    fun `measures a duration for both outcomes`() {
        val ok = RecordingTemplate({ Thread.sleep(15); "ok" }).execute(request())
        val bad = RecordingTemplate({ Thread.sleep(15); throw RuntimeException("no") }).execute(request())

        assertThat(ok.durationMs).isGreaterThanOrEqualTo(15)
        assertThat(bad.durationMs).isGreaterThanOrEqualTo(15)
    }

    @Test
    fun `still reports the outcome when persisting it fails`() {
        val result = RecordingTemplate({ "done" }, recordingThrows = true).execute(request())

        assertThat(result.succeeded).isTrue()
        assertThat(events).containsExactly("started", "execute", "succeeded", "recording-failure:db down")
    }

    @Test
    fun `restores the interrupt flag after an interrupted attempt`() {
        val result = RecordingTemplate({ throw InterruptedException("stop") }).execute(request())

        assertThat(result.succeeded).isFalse()
        assertThat(Thread.interrupted()).isTrue() // also clears the flag for later tests
    }

    @Test
    fun `lets JVM errors propagate rather than filing them as job failures`() {
        assertThatThrownBy { RecordingTemplate({ throw StackOverflowError("too deep") }).execute(request()) }
            .isInstanceOf(StackOverflowError::class.java)

        assertThat(events).containsExactly("started")
    }
}
