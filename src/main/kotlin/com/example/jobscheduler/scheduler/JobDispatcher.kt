package com.example.jobscheduler.scheduler

import com.example.jobscheduler.config.SchedulerProperties
import com.example.jobscheduler.repository.JobRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.concurrent.ExecutorService

/**
 * One poll tick: find due jobs, claim each one, hand the claim to a worker.
 *
 * The tick itself does no job work — it only ever performs short, bounded DB operations.
 * That is what keeps a slow job from delaying every other job's fire time, and what makes
 * a modest ShedLock `lockAtMostFor` safe.
 */
@Service
class JobDispatcher(
    private val jobs: JobRepository,
    private val claimService: JobClaimService,
    private val runner: RetryingJobRunner,
    @param:Qualifier("jobWorkerExecutor") private val workerExecutor: ExecutorService,
    private val properties: SchedulerProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** @return how many fire times this node claimed and dispatched. */
    fun dispatchDueJobs(): Int {
        val now = clock.instant()
        val due = jobs.findDueJobs(now, PageRequest.of(0, properties.batchSize))
        if (due.isEmpty()) return 0

        log.debug("{} job(s) due at {}", due.size, now)
        var dispatched = 0
        for (job in due) {
            val claimed = try {
                claimService.claimDueRun(job.id, now)
            } catch (e: Exception) {
                // One poisonous job must not abort the tick for the others.
                log.error("Failed to claim job '{}' ({})", job.name, job.id, e)
                null
            } ?: continue

            dispatched++
            submit(claimed)
        }
        if (due.size == properties.batchSize) {
            // Not an error, but worth surfacing: the next tick will drain the rest.
            log.warn("Poll tick hit batch-size {}; more jobs may be due", properties.batchSize)
        }
        return dispatched
    }

    /** Also used by the manual trigger endpoint, which claims its own run. */
    fun submit(claimed: ClaimedRun) {
        log.info(
            "Dispatching job '{}' run={} attempt={} scheduledFor={} trigger={}",
            claimed.jobName, claimed.runId, claimed.attempt, claimed.scheduledFor, claimed.triggerType,
        )
        workerExecutor.execute { runner.run(claimed) }
    }
}
