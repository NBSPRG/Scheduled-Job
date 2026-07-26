package com.example.jobscheduler.scheduler

import com.example.jobscheduler.AbstractIntegrationTest
import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.domain.TriggerType
import com.example.jobscheduler.repository.JobRepository
import com.example.jobscheduler.repository.JobRunRepository
import com.example.jobscheduler.service.JobService
import com.example.jobscheduler.web.dto.CreateJobRequest
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

/**
 * End-to-end through the real timer: a job created via the service actually fires, on its
 * own, at about the right moment, and leaves a correct trail behind.
 */
@SpringBootTest(
    properties = [
        "scheduler.poll-interval-ms=200",
        "scheduler.instance-id=test-node",
    ],
)
class SchedulerPollingIntegrationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var jobService: JobService
    @Autowired private lateinit var jobs: JobRepository
    @Autowired private lateinit var runs: JobRunRepository
    @Autowired private lateinit var clock: Clock

    private val firstPage = PageRequest.of(0, 50)

    @Test
    fun `fires a job on schedule and records one successful run per fire time`() {
        val createdAt = clock.instant()
        val job = jobService.create(
            CreateJobRequest(name = "every-second", cronExpression = "* * * * * *"),
        )
        assertThat(job.nextRunAt).isNotNull()

        await().atMost(Duration.ofSeconds(30)).untilAsserted {
            val successes = runsFor(job.id).filter { it.status == RunStatus.SUCCESS }
            assertThat(successes).isNotEmpty()
        }

        // Freeze the schedule so the assertions below see a stable set of rows.
        jobService.setEnabled(job.id, false)
        val recorded = runsFor(job.id)

        val run = recorded.last { it.status == RunStatus.SUCCESS }
        assertThat(run.executedBy).isEqualTo("test-node")
        assertThat(run.triggerType).isEqualTo(TriggerType.CRON)
        assertThat(run.attempt).isZero()
        assertThat(run.startedAt).isNotNull()
        assertThat(run.finishedAt).isNotNull()
        assertThat(run.durationMs).isNotNull()
        assertThat(run.errorMessage).isNull()

        // Fired near the intended time rather than at an arbitrary moment.
        assertThat(run.scheduledFor).isAfterOrEqualTo(createdAt.truncatedTo(ChronoUnit.SECONDS))
        assertThat(Duration.between(run.scheduledFor, run.startedAt)).isLessThan(Duration.ofSeconds(10))

        // No fire time is ever recorded twice — the invariant the unique index protects.
        assertThat(recorded.map { it.scheduledFor to it.attempt }).doesNotHaveDuplicates()
    }

    @Test
    fun `never fires a disabled job`() {
        val job = jobService.create(
            CreateJobRequest(name = "disabled", cronExpression = "* * * * * *", enabled = false),
        )

        assertThat(job.nextRunAt).isNull()
        Thread.sleep(2_000) // several poll ticks
        assertThat(runsFor(job.id)).isEmpty()
    }

    @Test
    fun `holds the poller lock in the shared lock table`() {
        jobService.create(CreateJobRequest(name = "lock-check", cronExpression = "* * * * * *"))

        await().atMost(Duration.ofSeconds(15)).untilAsserted {
            val owner = jdbcTemplate.queryForList(
                "SELECT locked_by FROM shedlock WHERE name = ?",
                String::class.java,
                JobPoller.POLL_LOCK_NAME,
            )
            assertThat(owner).hasSize(1)
        }
    }

    private fun runsFor(jobId: java.util.UUID) =
        runs.findByJobIdOrderByScheduledForDescAttemptDesc(jobId, firstPage).content
}
