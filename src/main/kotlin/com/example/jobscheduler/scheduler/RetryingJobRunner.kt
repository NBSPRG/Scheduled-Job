package com.example.jobscheduler.scheduler

import com.example.jobscheduler.execution.BackoffPolicy
import com.example.jobscheduler.execution.JobExecutionRequest
import com.example.jobscheduler.execution.JobExecutionTemplate
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Drives a claimed fire time through its attempts.
 *
 * Retries append a new `job_runs` row per attempt rather than overwriting the first one,
 * so history answers "how many times did this actually fail, and how long did each take"
 * — which a mutated attempt counter cannot.
 *
 * Runs on a worker thread, never the poll thread.
 */
@Service
class RetryingJobRunner(
    private val executor: JobExecutionTemplate,
    private val claimService: JobClaimService,
    private val backoffPolicy: BackoffPolicy,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun run(claimed: ClaimedRun) {
        var current = claimed
        while (true) {
            val isLastAttempt = current.attempt >= current.maxRetries
            val result = executor.execute(
                JobExecutionRequest(
                    jobId = current.jobId,
                    jobName = current.jobName,
                    payload = current.payload,
                    runId = current.runId,
                    attempt = current.attempt,
                    scheduledFor = current.scheduledFor,
                    timeout = current.timeout,
                    lastAttempt = isLastAttempt,
                ),
            )

            if (result.succeeded) return

            if (isLastAttempt) {
                log.error(
                    "Job '{}' exhausted {} retries for fire time {}; giving up",
                    current.jobName, current.maxRetries, current.scheduledFor,
                )
                return
            }

            val delay = backoffPolicy.delayAfter(current.attempt)
            log.info(
                "Job '{}' attempt {} failed; retrying in {}ms",
                current.jobName, current.attempt, delay.toMillis(),
            )
            try {
                Thread.sleep(delay.toMillis())
            } catch (e: InterruptedException) {
                // Shutting down. The failed attempt is already recorded as RETRYING; the
                // retry row is never created, so nothing claims to have run and didn't.
                Thread.currentThread().interrupt()
                log.warn("Interrupted while backing off job '{}'; abandoning retries", current.jobName)
                return
            }

            current = claimService.claimRetry(current) ?: run {
                log.warn("Retry attempt {} of job '{}' already claimed; standing down", current.attempt + 1, current.jobName)
                return
            }
        }
    }
}
