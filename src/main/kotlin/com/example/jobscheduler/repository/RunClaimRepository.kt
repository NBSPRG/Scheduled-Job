package com.example.jobscheduler.repository

import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.domain.TriggerType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Layer 2 of the idempotency guarantee.
 *
 * Deliberately raw JDBC rather than JPA: the whole point is a single atomic statement
 * whose outcome is "I own this fire time" or "somebody else does". JPA's flush /
 * dirty-checking model can't express `ON CONFLICT DO NOTHING` and the update count it
 * returns is what makes the decision.
 */
@Repository
class RunClaimRepository(private val jdbcTemplate: JdbcTemplate) {

    /**
     * Attempts to become the single owner of `(jobId, scheduledFor, attempt)`.
     *
     * @return the new run id, or null if another node (or an earlier tick) already claimed it.
     */
    fun claim(
        jobId: UUID,
        scheduledFor: Instant,
        attempt: Int,
        triggerType: TriggerType,
        claimedBy: String,
    ): UUID? {
        val runId = UUID.randomUUID()
        val inserted = jdbcTemplate.update(
            """
            INSERT INTO job_runs (id, job_id, status, attempt, scheduled_for, trigger_type, executed_by, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, now())
            ON CONFLICT (job_id, scheduled_for, attempt) DO NOTHING
            """.trimIndent(),
            runId,
            jobId,
            RunStatus.SCHEDULED.name,
            attempt,
            OffsetDateTime.ofInstant(scheduledFor, ZoneOffset.UTC),
            triggerType.name,
            claimedBy,
        )
        return if (inserted == 1) runId else null
    }
}
