package com.example.jobscheduler.scheduler

import com.example.jobscheduler.domain.Job
import com.example.jobscheduler.domain.TriggerType
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * A fire time this node has exclusively claimed, plus an immutable snapshot of the job
 * definition as it stood at claim time.
 *
 * Snapshotting is deliberate: the run executes on a worker thread after the claiming
 * transaction has closed, so passing a JPA entity would mean touching a detached entity
 * off-thread, and editing the job mid-run would silently change what is executing.
 */
data class ClaimedRun(
    val jobId: UUID,
    val jobName: String,
    val payload: String,
    val timeout: Duration,
    val maxRetries: Int,
    val runId: UUID,
    val attempt: Int,
    val scheduledFor: Instant,
    val triggerType: TriggerType,
) {
    companion object {
        fun of(job: Job, runId: UUID, attempt: Int, scheduledFor: Instant, triggerType: TriggerType) = ClaimedRun(
            jobId = job.id,
            jobName = job.name,
            payload = job.payload,
            timeout = Duration.ofSeconds(job.timeoutSeconds.toLong()),
            maxRetries = job.maxRetries,
            runId = runId,
            attempt = attempt,
            scheduledFor = scheduledFor,
            triggerType = triggerType,
        )
    }
}
