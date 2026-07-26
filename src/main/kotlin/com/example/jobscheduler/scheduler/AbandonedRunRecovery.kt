package com.example.jobscheduler.scheduler

import com.example.jobscheduler.repository.JobRunRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/**
 * A node killed mid-run leaves rows in RUNNING that nothing will ever finish. On restart
 * this node closes out *its own* stale rows (matched on `executed_by`) so run history
 * doesn't accumulate permanent liars.
 *
 * Scoped to this instance id deliberately — a node has no way to know whether another
 * replica's RUNNING row is dead or merely slow. Reaping other nodes' rows safely needs a
 * heartbeat/lease per run, which is noted as future work rather than faked here.
 */
@Component
class AbandonedRunRecovery(
    private val runs: JobRunRepository,
    private val clock: Clock,
    private val instanceId: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @EventListener(ApplicationReadyEvent::class)
    @Transactional
    fun failRunsAbandonedByThisNode() {
        val affected = runs.failAbandonedRunsFor(instanceId, clock.instant())
        if (affected > 0) {
            log.warn("Marked {} run(s) abandoned by previous incarnation of '{}' as FAILED", affected, instanceId)
        }
    }
}
