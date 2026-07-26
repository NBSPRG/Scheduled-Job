package com.example.jobscheduler.web.dto

import com.example.jobscheduler.domain.Job
import com.example.jobscheduler.domain.JobRun
import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.domain.TriggerType
import com.example.jobscheduler.scheduler.ClaimedRun
import com.example.jobscheduler.service.InvalidRequestException
import com.fasterxml.jackson.databind.JsonNode
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.data.domain.Page
import java.time.Instant
import java.util.UUID

data class CreateJobRequest(
    @field:NotBlank(message = "name is required")
    @field:Size(max = 200)
    val name: String,

    @field:NotBlank(message = "cronExpression is required")
    val cronExpression: String,

    /** IANA zone id. Cron fields are evaluated in this zone, which is what makes DST sane. */
    val timezone: String? = null,

    /** Free-form job definition; `type` selects the command. Defaults to `{"type":"noop"}`. */
    val payload: JsonNode? = null,

    @field:Min(0)
    @field:Max(20)
    val maxRetries: Int = 3,

    @field:Min(1)
    @field:Max(3600)
    val timeoutSeconds: Int = 30,

    val enabled: Boolean = true,
) {
    fun payloadAsString(): String = payload.toPayloadString()
}

data class UpdateJobRequest(
    @field:Size(max = 200)
    val name: String? = null,
    val cronExpression: String? = null,
    val timezone: String? = null,
    val payload: JsonNode? = null,
    @field:Min(0) @field:Max(20)
    val maxRetries: Int? = null,
    @field:Min(1) @field:Max(3600)
    val timeoutSeconds: Int? = null,
    val enabled: Boolean? = null,
) {
    fun payloadAsString(): String? = payload?.toPayloadString()
}

private fun JsonNode?.toPayloadString(): String {
    if (this == null || isNull) return "{}"
    if (!isObject) throw InvalidRequestException("payload must be a JSON object")
    return toString()
}

data class SetEnabledRequest(val enabled: Boolean)

data class JobResponse(
    val id: UUID,
    val name: String,
    val cronExpression: String,
    val timezone: String,
    val enabled: Boolean,
    val payload: JsonNode,
    val maxRetries: Int,
    val timeoutSeconds: Int,
    val nextRunAt: Instant?,
    val lastRunAt: Instant?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(job: Job, payload: JsonNode) = JobResponse(
            id = job.id,
            name = job.name,
            cronExpression = job.cronExpression,
            timezone = job.timezone,
            enabled = job.enabled,
            payload = payload,
            maxRetries = job.maxRetries,
            timeoutSeconds = job.timeoutSeconds,
            nextRunAt = job.nextRunAt,
            lastRunAt = job.lastRunAt,
            createdAt = job.createdAt,
            updatedAt = job.updatedAt,
        )
    }
}

data class JobRunResponse(
    val id: UUID,
    val jobId: UUID,
    val status: RunStatus,
    val attempt: Int,
    val scheduledFor: Instant,
    val triggerType: TriggerType,
    val executedBy: String?,
    val startedAt: Instant?,
    val finishedAt: Instant?,
    val durationMs: Long?,
    val errorMessage: String?,
) {
    companion object {
        fun from(run: JobRun) = JobRunResponse(
            id = run.id,
            jobId = run.jobId,
            status = run.status,
            attempt = run.attempt,
            scheduledFor = run.scheduledFor,
            triggerType = run.triggerType,
            executedBy = run.executedBy,
            startedAt = run.startedAt,
            finishedAt = run.finishedAt,
            durationMs = run.durationMs,
            errorMessage = run.errorMessage,
        )

        fun from(claimed: ClaimedRun) = JobRunResponse(
            id = claimed.runId,
            jobId = claimed.jobId,
            status = RunStatus.SCHEDULED,
            attempt = claimed.attempt,
            scheduledFor = claimed.scheduledFor,
            triggerType = claimed.triggerType,
            executedBy = null,
            startedAt = null,
            finishedAt = null,
            durationMs = null,
            errorMessage = null,
        )
    }
}

/** Stable pagination envelope, so the API isn't coupled to Spring's `Page` serialization. */
data class PageResponse<T>(
    val content: List<T>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
) {
    companion object {
        fun <E, T> of(page: Page<E>, mapper: (E) -> T) = PageResponse(
            content = page.content.map(mapper),
            page = page.number,
            size = page.size,
            totalElements = page.totalElements,
            totalPages = page.totalPages,
        )
    }
}
