package com.example.jobscheduler.command

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration

/** Does nothing but leave a trace. The default type, and what most tests schedule. */
@Component
class NoOpJobCommand : JobCommand {

    private val log = LoggerFactory.getLogger(javaClass)

    override val type = "noop"

    override fun execute(context: JobExecutionContext): String {
        log.info(
            "noop job='{}' run={} attempt={} scheduledFor={}",
            context.jobName, context.runId, context.attempt, context.scheduledFor,
        )
        return "ok"
    }
}

/**
 * Simulated workload, used to demonstrate durations, timeouts and retries without
 * needing a real downstream.
 *
 * Payload:
 * ```json
 * { "type": "simulate", "durationMs": 250, "failUntilAttempt": 2, "failEvery": 0 }
 * ```
 * `failUntilAttempt` fails every attempt with a lower index, so `2` means
 * "fail attempts 0 and 1, succeed on attempt 2" — a deterministic retry scenario.
 */
@Component
class SimulatedWorkJobCommand : JobCommand {

    private val log = LoggerFactory.getLogger(javaClass)

    override val type = "simulate"

    override fun execute(context: JobExecutionContext): String {
        val durationMs = context.longParam("durationMs", 0)
        val failUntilAttempt = context.intParam("failUntilAttempt", 0)
        val failEvery = context.intParam("failEvery", 0)

        if (durationMs > 0) {
            // Interruptible on purpose: this is what the timeout wrapper cancels.
            Thread.sleep(durationMs)
        }
        if (context.attempt < failUntilAttempt) {
            throw IllegalStateException("Simulated failure on attempt ${context.attempt}")
        }
        if (failEvery > 0 && context.scheduledFor.epochSecond % failEvery == 0L) {
            throw IllegalStateException("Simulated periodic failure at ${context.scheduledFor}")
        }
        log.debug("simulate job='{}' slept {}ms", context.jobName, durationMs)
        return "slept ${durationMs}ms"
    }
}

/**
 * Calls an HTTP endpoint. Any non-2xx response throws, which is what makes it retryable.
 *
 * Payload:
 * ```json
 * { "type": "http", "url": "https://example.com/hook", "method": "POST", "body": "..." }
 * ```
 */
@Component
class HttpJobCommand : JobCommand {

    private val log = LoggerFactory.getLogger(javaClass)

    // Connect/read timeouts are a floor; the per-job timeout_seconds is the real ceiling.
    private val restClient: RestClient = RestClient.builder()
        .requestFactory(
            org.springframework.http.client.SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(Duration.ofSeconds(5))
                setReadTimeout(Duration.ofSeconds(30))
            },
        )
        .build()

    override val type = "http"

    override fun execute(context: JobExecutionContext): String {
        val url = context.stringParam("url")
            ?: throw IllegalArgumentException("http job requires payload.url")
        val method = org.springframework.http.HttpMethod.valueOf(
            context.stringParam("method")?.uppercase() ?: "GET",
        )
        val body = context.stringParam("body")

        val response = restClient.method(method)
            .uri(url)
            .apply { if (body != null) body(body) }
            .retrieve()
            .toBodilessEntity()

        log.info("http job='{}' {} {} -> {}", context.jobName, method, url, response.statusCode.value())
        return "HTTP ${response.statusCode.value()}"
    }
}
