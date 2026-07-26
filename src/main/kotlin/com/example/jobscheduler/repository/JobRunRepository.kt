package com.example.jobscheduler.repository

import com.example.jobscheduler.domain.JobRun
import com.example.jobscheduler.domain.RunStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
interface JobRunRepository : JpaRepository<JobRun, UUID> {

    fun findByJobIdOrderByScheduledForDescAttemptDesc(jobId: UUID, pageable: Pageable): Page<JobRun>

    fun findByStatusOrderByScheduledForDesc(status: RunStatus, pageable: Pageable): Page<JobRun>

    fun findAllByOrderByScheduledForDesc(pageable: Pageable): Page<JobRun>

    fun findByJobIdAndScheduledFor(jobId: UUID, scheduledFor: Instant): List<JobRun>

    fun countByJobIdAndScheduledFor(jobId: UUID, scheduledFor: Instant): Long

    /**
     * Startup recovery: a node that died mid-run leaves rows stuck in RUNNING. Nothing
     * is going to finish them, so they are marked FAILED rather than lingering forever.
     */
    @Modifying
    @Query(
        """
        UPDATE JobRun r
        SET r.status = com.example.jobscheduler.domain.RunStatus.FAILED,
            r.finishedAt = :now,
            r.errorMessage = 'Abandoned: executing node did not report completion'
        WHERE r.status IN (
            com.example.jobscheduler.domain.RunStatus.RUNNING,
            com.example.jobscheduler.domain.RunStatus.SCHEDULED
        )
        AND r.executedBy = :instanceId
        """,
    )
    fun failAbandonedRunsFor(@Param("instanceId") instanceId: String, @Param("now") now: Instant): Int
}
