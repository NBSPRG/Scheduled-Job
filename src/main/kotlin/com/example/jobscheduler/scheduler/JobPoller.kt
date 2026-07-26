package com.example.jobscheduler.scheduler

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Layer 1 of the idempotency guarantee.
 *
 * Every replica runs this method on its own timer, but [SchedulerLock] makes the tick
 * itself mutually exclusive across the fleet: ShedLock performs a conditional
 * `UPDATE shedlock SET lock_until = ? WHERE name = ? AND lock_until <= now()`, and only
 * the node whose update affects a row proceeds. Because the provider is configured with
 * `usingDbTime()`, `now()` is Postgres' clock — container clock skew cannot hand the lock
 * to two nodes at once.
 *
 *  * `lockAtMostFor` is the safety valve: if this node dies mid-tick, the lock expires and
 *    the fleet keeps scheduling instead of going quiet forever. It must exceed the worst
 *    realistic tick duration — the tick only claims and dispatches, so 30s is generous.
 *  * `lockAtLeastFor` keeps the lock held for a minimum after a fast tick, so a node whose
 *    clock runs slightly ahead cannot immediately re-acquire and double-fire the same tick.
 *
 * Layer 1 alone is not sufficient — see [JobClaimService] for the DB-level claim that
 * holds even if this lock were lost entirely.
 */
@Component
@ConditionalOnProperty(name = ["scheduler.poller-enabled"], havingValue = "true", matchIfMissing = true)
class JobPoller(private val dispatcher: JobDispatcher) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedRateString = "\${scheduler.poll-interval-ms:5000}")
    @SchedulerLock(name = POLL_LOCK_NAME, lockAtMostFor = "PT30S", lockAtLeastFor = "PT1S")
    fun pollAndDispatch() {
        try {
            val dispatched = dispatcher.dispatchDueJobs()
            if (dispatched > 0) log.debug("Poll tick dispatched {} run(s)", dispatched)
        } catch (e: Exception) {
            // A thrown exception would kill this @Scheduled task for the JVM's lifetime.
            log.error("Poll tick failed", e)
        }
    }

    companion object {
        const val POLL_LOCK_NAME = "job-poller"
    }
}
