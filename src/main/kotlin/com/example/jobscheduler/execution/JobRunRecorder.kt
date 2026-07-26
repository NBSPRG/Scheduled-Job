package com.example.jobscheduler.execution

import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.repository.JobRunRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * The only writer of run status. Each call is its own short transaction —
 * [Propagation.REQUIRES_NEW] — so a RUNNING marker is visible to other nodes and to the
 * API immediately, instead of being trapped in a transaction that stays open for the
 * whole duration of the job.
 */
@Service
class JobRunRecorder(
    private val runs: JobRunRepository,
    private val clock: Clock,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun markRunning(runId: UUID): Instant {
        val now = clock.instant()
        val run = runs.findById(runId).orElseThrow { IllegalStateException("Run $runId disappeared") }
        run.status = RunStatus.RUNNING
        run.startedAt = now
        runs.save(run)
        return now
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun complete(runId: UUID, status: RunStatus, durationMs: Long, errorMessage: String?) {
        val run = runs.findById(runId).orElseThrow { IllegalStateException("Run $runId disappeared") }
        run.status = status
        run.finishedAt = clock.instant()
        run.durationMs = durationMs
        run.errorMessage = errorMessage?.take(MAX_ERROR_LENGTH)
        runs.save(run)
    }

    private companion object {
        // Errors are for humans reading history, not for storing stack traces verbatim.
        const val MAX_ERROR_LENGTH = 4_000
    }
}
