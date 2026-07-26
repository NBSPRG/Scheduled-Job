package com.example.jobscheduler.scheduler

import com.example.jobscheduler.AbstractIntegrationTest
import com.example.jobscheduler.JobSchedulerApplication
import com.example.jobscheduler.domain.Job
import com.example.jobscheduler.repository.JobRepository
import com.example.jobscheduler.repository.JobRunRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ConfigurableApplicationContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The test that justifies the idempotency claim.
 *
 * Two *independent application instances* — separate Spring contexts, separate connection
 * pools, separate ShedLock providers — race on the same job at the same fire time against
 * one shared Postgres. This exercises layer 2 (the unique index) directly: ShedLock is
 * bypassed by calling the claim path rather than the poller, so the DB-level guarantee has
 * to hold on its own. If it only worked because of the lock, this test would fail.
 *
 * Caveat, stated rather than papered over: two contexts in one JVM is not two hosts. What
 * it proves is that the coordination is entirely in Postgres and holds under genuine
 * concurrency; the `docker compose` demo covers the multi-process case.
 */
@SpringBootTest(
    properties = [
        "scheduler.poller-enabled=false",
        "scheduler.instance-id=node-a",
    ],
)
class ConcurrentClaimIntegrationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var jobs: JobRepository
    @Autowired private lateinit var runs: JobRunRepository
    @Autowired private lateinit var nodeA: JobClaimService

    private lateinit var secondNodeContext: ConfigurableApplicationContext
    private lateinit var nodeB: JobClaimService

    @BeforeEach
    fun startSecondNode() {
        secondNodeContext = SpringApplicationBuilder(JobSchedulerApplication::class.java)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.datasource.url=${postgres.jdbcUrl}",
                "--spring.datasource.username=${postgres.username}",
                "--spring.datasource.password=${postgres.password}",
                "--spring.flyway.enabled=false",
                "--scheduler.poller-enabled=false",
                "--scheduler.instance-id=node-b",
            )
        nodeB = secondNodeContext.getBean(JobClaimService::class.java)
    }

    @AfterEach
    fun stopSecondNode() {
        secondNodeContext.close()
    }

    @Test
    fun `two nodes racing on the same fire time produce exactly one run`() {
        val fireTime = Instant.parse("2026-03-01T10:00:00Z")
        val now = fireTime.plusSeconds(1)
        val jobIds = (1..ROUNDS).map { dueJob("race-$it", fireTime) }

        val pool = Executors.newFixedThreadPool(2)
        try {
            for (jobId in jobIds) {
                // Both nodes are released into the claim at the same moment.
                val barrier = CyclicBarrier(2)
                val attempts = listOf(nodeA, nodeB).map { node ->
                    pool.submit(
                        Callable {
                            barrier.await(10, TimeUnit.SECONDS)
                            node.claimDueRun(jobId, now)
                        },
                    )
                }
                val winners = attempts.mapNotNull { it.get(20, TimeUnit.SECONDS) }

                assertThat(winners)
                    .describedAs("exactly one node may claim fire time %s of job %s", fireTime, jobId)
                    .hasSize(1)
                assertThat(runs.findByJobIdAndScheduledFor(jobId, fireTime)).hasSize(1)
            }
        } finally {
            pool.shutdownNow()
        }

        // And the losers left nothing behind anywhere.
        assertThat(runs.count()).isEqualTo(ROUNDS.toLong())
        assertThat(runs.findAll().map { it.executedBy }).allMatch { it in setOf("node-a", "node-b") }
    }

    @Test
    fun `the winning node is the one that advances the schedule`() {
        val fireTime = Instant.parse("2026-03-01T10:00:00Z")
        val jobId = dueJob("advance-once", fireTime)

        val first = nodeA.claimDueRun(jobId, fireTime.plusSeconds(1))
        val second = nodeB.claimDueRun(jobId, fireTime.plusSeconds(1))

        assertThat(first).isNotNull()
        assertThat(second).describedAs("the fire time is gone, so node-b has nothing to claim").isNull()

        val reloaded = jobs.findById(jobId).orElseThrow()
        assertThat(reloaded.nextRunAt).isAfter(fireTime)
        assertThat(reloaded.version).isEqualTo(1) // advanced exactly once
        assertThat(runs.findByJobIdAndScheduledFor(jobId, fireTime)).hasSize(1)
    }

    @Test
    fun `a node that loses the race does not execute anything`() {
        val fireTime = Instant.parse("2026-03-01T10:00:00Z")
        val jobId = dueJob("no-phantom-runs", fireTime)

        nodeA.claimDueRun(jobId, fireTime.plusSeconds(1))
        // Same node, replayed tick: still nothing to claim.
        val replay = nodeA.claimDueRun(jobId, fireTime.plusSeconds(1))

        assertThat(replay).isNull()
        assertThat(runs.count()).isEqualTo(1)
    }

    /** A job already due at [fireTime], written straight to the DB for precise control. */
    private fun dueJob(name: String, fireTime: Instant): UUID =
        jobs.save(
            Job(
                name = name,
                cronExpression = "0 * * * *",
                payload = """{"type":"noop"}""",
                nextRunAt = fireTime,
            ),
        ).id

    private companion object {
        /** Repeated rounds: a single race is easy to win by luck. */
        const val ROUNDS = 15
    }
}
