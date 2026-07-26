package com.example.jobscheduler.scheduler

import com.example.jobscheduler.domain.TriggerType
import com.example.jobscheduler.execution.BackoffPolicy
import com.example.jobscheduler.execution.ExecutionResult
import com.example.jobscheduler.execution.JobExecutionRequest
import com.example.jobscheduler.execution.JobExecutionTemplate
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Retry *accounting* is what this covers: how many attempts run, which run row each uses,
 * and which attempt is told it is the last (that flag is what decides RETRYING vs FAILED).
 */
class RetryingJobRunnerTest {

    private val executor = mockk<JobExecutionTemplate>()
    private val claimService = mockk<JobClaimService>()
    private val backoffPolicy = BackoffPolicy { Duration.ZERO }
    private val runner = RetryingJobRunner(executor, claimService, backoffPolicy)

    private val claim = ClaimedRun(
        jobId = UUID.randomUUID(),
        jobName = "flaky-job",
        payload = "{}",
        timeout = Duration.ofSeconds(5),
        maxRetries = 2,
        runId = UUID.randomUUID(),
        attempt = 0,
        scheduledFor = Instant.parse("2026-03-01T10:00:00Z"),
        triggerType = TriggerType.CRON,
    )

    private fun success() = ExecutionResult(true, "ok", null, 5)
    private fun failure() = ExecutionResult(false, null, IllegalStateException("boom"), 5)

    @Test
    fun `does not retry a successful attempt`() {
        every { executor.execute(any()) } returns success()

        runner.run(claim)

        verify(exactly = 1) { executor.execute(any()) }
        verify(exactly = 0) { claimService.claimRetry(any()) }
    }

    @Test
    fun `retries until an attempt succeeds`() {
        val requests = mutableListOf<JobExecutionRequest>()
        every { executor.execute(capture(requests)) } returnsMany listOf(failure(), success())
        every { claimService.claimRetry(any()) } answers {
            val previous = firstArg<ClaimedRun>()
            previous.copy(runId = UUID.randomUUID(), attempt = previous.attempt + 1)
        }

        runner.run(claim)

        assertThat(requests.map { it.attempt }).containsExactly(0, 1)
        // Each attempt gets its own run row, so history keeps both.
        assertThat(requests.map { it.runId }.toSet()).hasSize(2)
        verify(exactly = 1) { claimService.claimRetry(any()) }
    }

    @Test
    fun `stops after the retry budget is spent and marks only the final attempt as last`() {
        val requests = mutableListOf<JobExecutionRequest>()
        every { executor.execute(capture(requests)) } returns failure()
        every { claimService.claimRetry(any()) } answers {
            val previous = firstArg<ClaimedRun>()
            previous.copy(runId = UUID.randomUUID(), attempt = previous.attempt + 1)
        }

        runner.run(claim)

        // maxRetries = 2 means one original attempt plus two retries.
        assertThat(requests.map { it.attempt }).containsExactly(0, 1, 2)
        assertThat(requests.map { it.lastAttempt }).containsExactly(false, false, true)
    }

    @Test
    fun `runs exactly once when retries are disabled`() {
        val requests = mutableListOf<JobExecutionRequest>()
        every { executor.execute(capture(requests)) } returns failure()

        runner.run(claim.copy(maxRetries = 0))

        assertThat(requests).hasSize(1)
        assertThat(requests.single().lastAttempt).isTrue()
        verify(exactly = 0) { claimService.claimRetry(any()) }
    }

    /**
     * If another node somehow owns the retry, this node must stand down rather than
     * execute an attempt it does not have a run row for.
     */
    @Test
    fun `stands down when the retry attempt cannot be claimed`() {
        every { executor.execute(any()) } returns failure()
        every { claimService.claimRetry(any()) } returns null

        runner.run(claim)

        verify(exactly = 1) { executor.execute(any()) }
    }

    @Test
    fun `waits the backoff the policy asks for between attempts`() {
        val requestedFor = mutableListOf<Int>()
        val recordingPolicy = BackoffPolicy { failedAttempt ->
            requestedFor += failedAttempt
            Duration.ZERO
        }
        every { executor.execute(any()) } returns failure()
        every { claimService.claimRetry(any()) } answers {
            val previous = firstArg<ClaimedRun>()
            previous.copy(runId = UUID.randomUUID(), attempt = previous.attempt + 1)
        }

        RetryingJobRunner(executor, claimService, recordingPolicy).run(claim)

        assertThat(requestedFor).containsExactly(0, 1)
    }
}
