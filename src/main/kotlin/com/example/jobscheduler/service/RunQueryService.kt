package com.example.jobscheduler.service

import com.example.jobscheduler.domain.JobRun
import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.repository.JobRunRepository
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class RunQueryService(
    private val runs: JobRunRepository,
    private val jobService: JobService,
) {
    /**
     * History for one job, newest fire time first and newest attempt first within a fire
     * time — i.e. the most recent thing that happened is the first row.
     */
    @Transactional(readOnly = true)
    fun runsForJob(jobId: UUID, pageable: Pageable): Page<JobRun> {
        jobService.get(jobId) // 404 rather than an empty page for an unknown job
        return runs.findByJobIdOrderByScheduledForDescAttemptDesc(jobId, pageable)
    }

    @Transactional(readOnly = true)
    fun runs(status: RunStatus?, pageable: Pageable): Page<JobRun> =
        if (status == null) {
            runs.findAllByOrderByScheduledForDesc(pageable)
        } else {
            runs.findByStatusOrderByScheduledForDesc(status, pageable)
        }

    @Transactional(readOnly = true)
    fun get(runId: UUID): JobRun = runs.findById(runId).orElseThrow { RunNotFoundException(runId) }
}

class RunNotFoundException(id: UUID) : RuntimeException("Run $id not found")
