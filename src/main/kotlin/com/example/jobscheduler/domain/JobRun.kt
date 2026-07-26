package com.example.jobscheduler.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * One attempt at one fire time. Rows are append-only apart from the status/timing
 * columns of the attempt currently in flight, so history stays auditable.
 */
@Entity
@Table(name = "job_runs")
class JobRun(
    @Id
    var id: UUID = UUID.randomUUID(),

    @Column(name = "job_id", nullable = false)
    var jobId: UUID = UUID.randomUUID(),

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: RunStatus = RunStatus.SCHEDULED,

    /** 0 for the original attempt, 1..maxRetries for retries. */
    @Column(nullable = false)
    var attempt: Int = 0,

    @Column(name = "scheduled_for", nullable = false)
    var scheduledFor: Instant = Instant.EPOCH,

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false)
    var triggerType: TriggerType = TriggerType.CRON,

    @Column(name = "executed_by")
    var executedBy: String? = null,

    @Column(name = "started_at")
    var startedAt: Instant? = null,

    @Column(name = "finished_at")
    var finishedAt: Instant? = null,

    @Column(name = "duration_ms")
    var durationMs: Long? = null,

    @Column(name = "error_message")
    var errorMessage: String? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant = Instant.now(),
)

enum class RunStatus {
    /** Claimed by a node, not started yet. */
    SCHEDULED,
    RUNNING,
    SUCCESS,

    /** Terminal failure: retries exhausted, or the job was not retryable. */
    FAILED,

    /** This attempt failed and a further attempt was scheduled. */
    RETRYING,
    ;

    val isTerminal: Boolean get() = this == SUCCESS || this == FAILED
}

enum class TriggerType {
    CRON,
    MANUAL,
}
