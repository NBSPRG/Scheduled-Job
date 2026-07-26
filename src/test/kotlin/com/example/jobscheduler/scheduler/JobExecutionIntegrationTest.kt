package com.example.jobscheduler.scheduler

import com.example.jobscheduler.AbstractIntegrationTest
import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.repository.JobRunRepository
import com.example.jobscheduler.service.JobService
import com.example.jobscheduler.web.dto.CreateJobRequest
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest
import java.util.UUID

/**
 * Execution semantics against a real database, driven synchronously.
 *
 * The poller is off here on purpose: these tests are about *what gets recorded* for
 * success, failure, retry and timeout, and letting a one-second cron fire in the
 * background would make the row set nondeterministic. The pipeline under test is still
 * the production one — claim, then [RetryingJobRunner].
 */
@SpringBootTest(
    properties = [
        "scheduler.poller-enabled=false",
        "scheduler.retry.base-delay-ms=10",
        "scheduler.retry.max-delay-ms=50",
        "scheduler.retry.jitter-ms=0",
        "scheduler.instance-id=exec-node",
    ],
)
class JobExecutionIntegrationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var jobService: JobService
    @Autowired private lateinit var claimService: JobClaimService
    @Autowired private lateinit var runner: RetryingJobRunner
    @Autowired private lateinit var runs: JobRunRepository
    @Autowired private lateinit var objectMapper: ObjectMapper

    @Test
    fun `records a successful run with timings`() {
        val jobId = createJob("""{"type":"simulate","durationMs":40}""")

        runNow(jobId)

        val run = historyFor(jobId).single()
        assertThat(run.status).isEqualTo(RunStatus.SUCCESS)
        assertThat(run.attempt).isZero()
        assertThat(run.durationMs).isGreaterThanOrEqualTo(40)
        assertThat(run.startedAt).isNotNull()
        assertThat(run.finishedAt).isNotNull()
        assertThat(run.errorMessage).isNull()
        assertThat(run.executedBy).isEqualTo("exec-node")
    }

    @Test
    fun `records a terminal failure with the cause and the duration`() {
        val jobId = createJob("""{"type":"simulate","failUntilAttempt":99}""", maxRetries = 0)

        runNow(jobId)

        val run = historyFor(jobId).single()
        assertThat(run.status).isEqualTo(RunStatus.FAILED)
        assertThat(run.errorMessage).contains("Simulated failure")
        assertThat(run.durationMs).isNotNull()
        assertThat(run.finishedAt).isNotNull()
    }

    /**
     * The behaviour the "history stays auditable" claim rests on: two failures and a
     * success leave three rows, not one row with a counter.
     */
    @Test
    fun `retries append one row per attempt and stop once an attempt succeeds`() {
        val jobId = createJob("""{"type":"simulate","failUntilAttempt":2}""", maxRetries = 3)

        runNow(jobId)

        val history = historyFor(jobId).sortedBy { it.attempt }
        assertThat(history).hasSize(3)
        assertThat(history.map { it.attempt }).containsExactly(0, 1, 2)
        assertThat(history.map { it.status })
            .containsExactly(RunStatus.RETRYING, RunStatus.RETRYING, RunStatus.SUCCESS)
        assertThat(history[0].errorMessage).contains("Simulated failure on attempt 0")
        assertThat(history[1].errorMessage).contains("Simulated failure on attempt 1")
        assertThat(history[2].errorMessage).isNull()
        // Every attempt belongs to the same fire time.
        assertThat(history.map { it.scheduledFor }.distinct()).hasSize(1)
    }

    @Test
    fun `marks the last attempt FAILED once the retry budget is spent`() {
        val jobId = createJob("""{"type":"simulate","failUntilAttempt":99}""", maxRetries = 2)

        runNow(jobId)

        val history = historyFor(jobId).sortedBy { it.attempt }
        assertThat(history).hasSize(3)
        assertThat(history.map { it.status })
            .containsExactly(RunStatus.RETRYING, RunStatus.RETRYING, RunStatus.FAILED)
    }

    @Test
    fun `abandons an attempt that outlives the job timeout`() {
        val jobId = createJob(
            """{"type":"simulate","durationMs":10000}""",
            maxRetries = 0,
            timeoutSeconds = 1,
        )

        runNow(jobId)

        val run = historyFor(jobId).single()
        assertThat(run.status).isEqualTo(RunStatus.FAILED)
        assertThat(run.errorMessage).contains("JobTimeoutException")
        // Failed fast at the deadline rather than running for the full 10s.
        assertThat(run.durationMs!!).isLessThan(5_000)
    }

    @Test
    fun `refuses to claim the same fire time twice`() {
        val jobId = createJob("{}")
        val first = claimService.claimManualRun(jobId)!!

        // Same job, same instant, same attempt — the unique index rejects the second insert.
        val duplicate = jdbcTemplate.update(
            """
            INSERT INTO job_runs (id, job_id, status, attempt, scheduled_for, trigger_type, executed_by, created_at)
            VALUES (?, ?, 'SCHEDULED', 0, ?, 'MANUAL', 'other-node', now())
            ON CONFLICT (job_id, scheduled_for, attempt) DO NOTHING
            """.trimIndent(),
            UUID.randomUUID(),
            jobId,
            java.time.OffsetDateTime.ofInstant(first.scheduledFor, java.time.ZoneOffset.UTC),
        )

        assertThat(duplicate).isZero()
        assertThat(runs.countByJobIdAndScheduledFor(jobId, first.scheduledFor)).isEqualTo(1)
    }

    private fun createJob(payload: String, maxRetries: Int = 0, timeoutSeconds: Int = 30): UUID =
        jobService.create(
            CreateJobRequest(
                name = "job-${UUID.randomUUID()}",
                // Far-future schedule: nothing fires unless this test asks it to.
                cronExpression = "0 0 1 1 *",
                payload = objectMapper.readTree(payload),
                maxRetries = maxRetries,
                timeoutSeconds = timeoutSeconds,
            ),
        ).id

    /** Claims and runs on the calling thread, so assertions need no polling. */
    private fun runNow(jobId: UUID) {
        val claimed = requireNotNull(claimService.claimManualRun(jobId)) { "could not claim a run for $jobId" }
        runner.run(claimed)
    }

    private fun historyFor(jobId: UUID) =
        runs.findByJobIdOrderByScheduledForDescAttemptDesc(jobId, PageRequest.of(0, 50)).content
}
