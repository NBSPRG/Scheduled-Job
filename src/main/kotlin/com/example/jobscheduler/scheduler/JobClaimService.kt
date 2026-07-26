package com.example.jobscheduler.scheduler

import com.example.jobscheduler.config.MissedRunPolicy
import com.example.jobscheduler.config.SchedulerProperties
import com.example.jobscheduler.domain.Job
import com.example.jobscheduler.domain.TriggerType
import com.example.jobscheduler.repository.JobRepository
import com.example.jobscheduler.repository.RunClaimRepository
import com.example.jobscheduler.trigger.TriggerCalculator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Owns the atomic "claim a fire time and advance the schedule" step.
 *
 * A separate bean from [JobDispatcher] on purpose: `@Transactional` is proxy-based, so a
 * dispatcher calling its own transactional method would silently run with no transaction
 * at all — the classic Spring self-invocation trap, and here it would break the guarantee
 * that claiming a run and advancing `next_run_at` commit together.
 */
@Service
class JobClaimService(
    private val jobs: JobRepository,
    private val claims: RunClaimRepository,
    private val triggerCalculator: TriggerCalculator,
    private val properties: SchedulerProperties,
    private val clock: Clock,
    private val instanceId: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Claims the job's current due fire time.
     *
     * Both effects commit atomically:
     *  1. insert the `job_runs` row for `(jobId, nextRunAt, attempt 0)` — the winner of
     *     this insert is the only node that will execute this fire time;
     *  2. advance `jobs.next_run_at`, which removes the job from every node's due query.
     *
     * @return the claim, or null if the job is gone/disabled/not due, or another node won.
     */
    @Transactional
    fun claimDueRun(jobId: UUID, now: Instant = clock.instant()): ClaimedRun? {
        val job = jobs.findByIdAndDeletedFalse(jobId).orElse(null) ?: return null
        if (!job.enabled) return null
        val fireTime = job.nextRunAt ?: return null
        if (fireTime.isAfter(now)) return null

        val runId = claims.claim(jobId, fireTime, ATTEMPT_ZERO, TriggerType.CRON, instanceId)
        if (runId == null) {
            log.debug("Fire time {} of job '{}' already claimed elsewhere", fireTime, job.name)
            return null
        }

        job.nextRunAt = computeNextRunAt(job, fireTime, now)
        job.lastRunAt = now
        jobs.save(job)

        return ClaimedRun.of(job, runId, ATTEMPT_ZERO, fireTime, TriggerType.CRON)
    }

    /**
     * Claims an out-of-band "run now". Uses `now` as the fire time and leaves the cron
     * schedule untouched, so a manual run never displaces a scheduled one.
     */
    @Transactional
    fun claimManualRun(jobId: UUID): ClaimedRun? {
        val job = jobs.findByIdAndDeletedFalse(jobId).orElse(null) ?: return null
        val now = clock.instant()
        val runId = claims.claim(jobId, now, ATTEMPT_ZERO, TriggerType.MANUAL, instanceId) ?: return null
        return ClaimedRun.of(job, runId, ATTEMPT_ZERO, now, TriggerType.MANUAL)
    }

    /** Claims the next attempt of a fire time already owned by this node. */
    fun claimRetry(previous: ClaimedRun): ClaimedRun? {
        val nextAttempt = previous.attempt + 1
        val runId = claims.claim(
            previous.jobId,
            previous.scheduledFor,
            nextAttempt,
            previous.triggerType,
            instanceId,
        ) ?: return null
        return previous.copy(runId = runId, attempt = nextAttempt)
    }

    /**
     * Where the missed-run policy is actually applied.
     *
     * [MissedRunPolicy.SKIP] measures from now, so downtime is not replayed.
     * [MissedRunPolicy.CATCH_UP] measures from the fire time just consumed, so the next
     * poll picks up the following missed tick and the backlog drains one tick per poll.
     */
    private fun computeNextRunAt(job: Job, firedAt: Instant, now: Instant): Instant? {
        val zone = resolveZone(job)
        val reference = when (properties.missedRunPolicy) {
            MissedRunPolicy.SKIP -> maxOf(firedAt, now)
            MissedRunPolicy.CATCH_UP -> firedAt
        }
        val next = try {
            triggerCalculator.nextFireTime(job.cronExpression, zone, reference)
        } catch (e: IllegalArgumentException) {
            // Cron became unparseable (e.g. hand-edited in the DB). Park the job rather
            // than letting the poller throw on every tick.
            log.error("Parking job '{}' ({}): cron '{}' is invalid", job.name, job.id, job.cronExpression, e)
            null
        }
        if (next == null) {
            log.warn("Job '{}' has no further fire times; parking it", job.name)
            return null
        }
        // Strictly-after is guaranteed by the calculator; assert it anyway, because a
        // non-advancing next_run_at would mean an infinite claim loop.
        check(next.isAfter(firedAt)) { "Trigger did not advance past $firedAt for job ${job.id}" }
        return next
    }

    fun resolveZone(job: Job): ZoneId =
        try {
            ZoneId.of(job.timezone)
        } catch (e: Exception) {
            log.warn("Job '{}' has invalid timezone '{}'; falling back to UTC", job.name, job.timezone)
            ZoneId.of("UTC")
        }

    private companion object {
        const val ATTEMPT_ZERO = 0
    }
}
