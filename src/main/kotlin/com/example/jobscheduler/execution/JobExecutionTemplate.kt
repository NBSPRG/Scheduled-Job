package com.example.jobscheduler.execution

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Everything one attempt needs, snapshotted so no JPA entity crosses a thread boundary. */
data class JobExecutionRequest(
    val jobId: UUID,
    val jobName: String,
    val payload: String,
    val runId: UUID,
    val attempt: Int,
    val scheduledFor: Instant,
    val timeout: Duration,
    /** True when no retry follows, which decides FAILED vs RETRYING on failure. */
    val lastAttempt: Boolean,
)

data class ExecutionResult(
    val succeeded: Boolean,
    val note: String?,
    val error: Throwable?,
    val durationMs: Long,
) {
    val errorMessage: String?
        get() = error?.let { "${it::class.simpleName}: ${it.message ?: "(no message)"}" }
}

/**
 * Template Method: the run lifecycle — start, time, execute, classify, record — is fixed
 * here so every attempt is accounted for identically. Subclasses supply only the work
 * ([doExecute]) and where the outcome is written ([onStarted], [onSucceeded], [onFailed]).
 *
 * Invariant: [execute] never throws. A scheduler that lets an exception escape the
 * lifecycle loses the run record, which is exactly the bug run history exists to catch.
 */
abstract class JobExecutionTemplate {

    fun execute(request: JobExecutionRequest): ExecutionResult {
        onStarted(request)
        val startedAt = currentInstant()
        return try {
            val note = doExecute(request)
            complete(request, startedAt, note, null)
        } catch (e: InterruptedException) {
            // Shutdown or cancellation: record the failure, then restore the flag so the
            // pool's own shutdown handling still sees it.
            Thread.currentThread().interrupt()
            complete(request, startedAt, null, e)
        } catch (e: VirtualMachineError) {
            // OOM and friends: the JVM is not in a state where recording anything is
            // meaningful, so let it propagate rather than pretending this was a job bug.
            throw e
        } catch (e: Throwable) {
            complete(request, startedAt, null, e)
        }
    }

    private fun complete(
        request: JobExecutionRequest,
        startedAt: Instant,
        note: String?,
        error: Throwable?,
    ): ExecutionResult {
        val durationMs = Duration.between(startedAt, currentInstant()).toMillis()
        val result = ExecutionResult(error == null, note, error, durationMs)
        // Recording must not mask the outcome: a failure to persist is logged by the
        // subclass hook, but the caller still learns what the job actually did.
        runCatching {
            if (result.succeeded) onSucceeded(request, result) else onFailed(request, result)
        }.onFailure { onRecordingFailure(request, result, it) }
        return result
    }

    /** The actual work. Throwing signals failure. */
    protected abstract fun doExecute(request: JobExecutionRequest): String?

    protected open fun currentInstant(): Instant = Instant.now()

    protected open fun onStarted(request: JobExecutionRequest) {}

    protected open fun onSucceeded(request: JobExecutionRequest, result: ExecutionResult) {}

    protected open fun onFailed(request: JobExecutionRequest, result: ExecutionResult) {}

    protected open fun onRecordingFailure(
        request: JobExecutionRequest,
        result: ExecutionResult,
        error: Throwable,
    ) {}
}
