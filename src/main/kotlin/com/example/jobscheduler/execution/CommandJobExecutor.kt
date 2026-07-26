package com.example.jobscheduler.execution

import com.example.jobscheduler.command.JobCommandFactory
import com.example.jobscheduler.command.JobExecutionContext
import com.example.jobscheduler.domain.RunStatus
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.concurrent.Callable

/**
 * Concrete [JobExecutionTemplate]: resolves the payload to a [com.example.jobscheduler.command.JobCommand],
 * runs it under the job's timeout, and persists the outcome.
 *
 * Note it fills in the *hooks* only — the ordering guarantees (always record a start,
 * always record exactly one terminal status, never throw) live in the base class and are
 * therefore shared by any future executor.
 */
@Component
class CommandJobExecutor(
    private val commandFactory: JobCommandFactory,
    private val timeoutExecutor: AttemptTimeoutExecutor,
    private val recorder: JobRunRecorder,
    private val clock: Clock,
) : JobExecutionTemplate() {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun currentInstant(): Instant = clock.instant()

    override fun doExecute(request: JobExecutionRequest): String? {
        val payload = commandFactory.parsePayload(request.payload)
        val command = commandFactory.resolve(payload)
        val context = JobExecutionContext(
            jobId = request.jobId,
            jobName = request.jobName,
            runId = request.runId,
            attempt = request.attempt,
            scheduledFor = request.scheduledFor,
            payload = payload,
        )
        return timeoutExecutor.callWithTimeout(request.timeout, Callable { command.execute(context) })
    }

    override fun onStarted(request: JobExecutionRequest) {
        recorder.markRunning(request.runId)
        log.debug("Run {} started job='{}' attempt={}", request.runId, request.jobName, request.attempt)
    }

    override fun onSucceeded(request: JobExecutionRequest, result: ExecutionResult) {
        recorder.complete(request.runId, RunStatus.SUCCESS, result.durationMs, null)
        log.info(
            "Job '{}' SUCCESS run={} attempt={} scheduledFor={} durationMs={}",
            request.jobName, request.runId, request.attempt, request.scheduledFor, result.durationMs,
        )
    }

    override fun onFailed(request: JobExecutionRequest, result: ExecutionResult) {
        // RETRYING vs FAILED is decided by the caller (which knows the retry budget) and
        // carried on the request, so each run row is written exactly once.
        val status = if (request.lastAttempt) RunStatus.FAILED else RunStatus.RETRYING
        recorder.complete(request.runId, status, result.durationMs, result.errorMessage)
        log.warn(
            "Job '{}' {} run={} attempt={} durationMs={} error={}",
            request.jobName, status, request.runId, request.attempt, result.durationMs, result.errorMessage,
        )
    }

    override fun onRecordingFailure(
        request: JobExecutionRequest,
        result: ExecutionResult,
        error: Throwable,
    ) {
        log.error(
            "Failed to persist outcome of run {} (job='{}', succeeded={}); run may be left mid-flight",
            request.runId, request.jobName, result.succeeded, error,
        )
    }
}
