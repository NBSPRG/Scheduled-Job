package com.example.jobscheduler.execution

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs one attempt with a hard deadline.
 *
 * The work is handed to a *different* pool than the caller's, because cancelling a Future
 * interrupts the thread the work runs on — so the thread waiting on the deadline cannot
 * be the same thread. This is what stops a hung job from occupying a worker forever, and
 * (combined with dispatching off the poll thread) what stops it from stalling the poller.
 */
@Component
class AttemptTimeoutExecutor(
    @param:Qualifier("jobAttemptExecutor") private val executor: ExecutorService,
) {
    fun <T> callWithTimeout(timeout: Duration, work: Callable<T>): T {
        val future = executor.submit(work)
        return try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw JobTimeoutException(timeout, e)
        } catch (e: ExecutionException) {
            // Unwrap so the recorded error is the job's failure, not the wrapper's.
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        }
    }
}

/**
 * Cooperative: the interrupt is delivered, but a command that ignores interruption keeps
 * burning a thread in the attempt pool until it finishes on its own. The run is recorded
 * as failed either way.
 */
class JobTimeoutException(timeout: Duration, cause: Throwable? = null) :
    RuntimeException("Job attempt exceeded timeout of ${timeout.toSeconds()}s", cause)
