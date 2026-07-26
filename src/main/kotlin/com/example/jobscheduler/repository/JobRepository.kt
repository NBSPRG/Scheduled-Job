package com.example.jobscheduler.repository

import com.example.jobscheduler.domain.Job
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.Optional
import java.util.UUID

@Repository
interface JobRepository : JpaRepository<Job, UUID> {

    fun findByIdAndDeletedFalse(id: UUID): Optional<Job>

    fun findAllByDeletedFalse(pageable: Pageable): Page<Job>

    fun existsByNameAndDeletedFalse(name: String): Boolean

    /**
     * The poller's entire read path. Hits `idx_jobs_due` — no cron math, no table scan.
     * Ordered oldest-due-first so a backlog drains fairly instead of starving old jobs.
     */
    @Query(
        """
        SELECT j FROM Job j
        WHERE j.deleted = false
          AND j.enabled = true
          AND j.nextRunAt IS NOT NULL
          AND j.nextRunAt <= :now
        ORDER BY j.nextRunAt ASC
        """,
    )
    fun findDueJobs(@Param("now") now: Instant, pageable: Pageable): List<Job>
}
