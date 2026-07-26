package com.example.jobscheduler.service

import com.example.jobscheduler.command.JobCommandFactory
import com.example.jobscheduler.domain.Job
import com.example.jobscheduler.repository.JobRepository
import com.example.jobscheduler.scheduler.ClaimedRun
import com.example.jobscheduler.scheduler.JobClaimService
import com.example.jobscheduler.scheduler.JobDispatcher
import com.example.jobscheduler.trigger.TriggerCalculator
import com.example.jobscheduler.web.dto.CreateJobRequest
import com.example.jobscheduler.web.dto.UpdateJobRequest
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.ZoneId
import java.util.UUID

@Service
class JobService(
    private val jobs: JobRepository,
    private val triggerCalculator: TriggerCalculator,
    private val commandFactory: JobCommandFactory,
    private val claimService: JobClaimService,
    private val dispatcher: JobDispatcher,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun create(request: CreateJobRequest): Job {
        val timezone = resolveZone(request.timezone)
        // Reject a bad cron or an unrunnable payload here, at the boundary — not at 3am
        // on the poll thread.
        triggerCalculator.validate(request.cronExpression)
        val payload = request.payloadAsString()
        commandFactory.validate(payload)

        val job = Job(
            name = request.name.trim(),
            cronExpression = request.cronExpression.trim(),
            timezone = timezone.id,
            enabled = request.enabled,
            payload = payload,
            maxRetries = request.maxRetries,
            timeoutSeconds = request.timeoutSeconds,
        )
        job.nextRunAt = if (job.enabled) nextFireTime(job) else null
        val saved = jobs.save(job)
        log.info("Created job '{}' ({}) cron='{}' nextRunAt={}", saved.name, saved.id, saved.cronExpression, saved.nextRunAt)
        return saved
    }

    @Transactional(readOnly = true)
    fun get(id: UUID): Job = jobs.findByIdAndDeletedFalse(id).orElseThrow { JobNotFoundException(id) }

    @Transactional(readOnly = true)
    fun list(pageable: Pageable): Page<Job> = jobs.findAllByDeletedFalse(pageable)

    @Transactional
    fun update(id: UUID, request: UpdateJobRequest): Job {
        val job = get(id)
        request.name?.let { job.name = it.trim() }
        request.maxRetries?.let { job.maxRetries = it }
        request.timeoutSeconds?.let { job.timeoutSeconds = it }
        request.payload?.let {
            val payload = request.payloadAsString()!!
            commandFactory.validate(payload)
            job.payload = payload
        }

        val scheduleChanged = request.cronExpression != null || request.timezone != null
        request.cronExpression?.let {
            triggerCalculator.validate(it)
            job.cronExpression = it.trim()
        }
        request.timezone?.let { job.timezone = resolveZone(it).id }
        request.enabled?.let { job.enabled = it }

        // Recompute from now rather than from the old fire time: if the schedule changed,
        // the stored next_run_at was derived from a schedule that no longer exists.
        job.nextRunAt = when {
            !job.enabled -> null
            scheduleChanged || job.nextRunAt == null -> nextFireTime(job)
            else -> job.nextRunAt
        }

        return jobs.save(job)
    }

    /** Soft delete: history rows keep a valid FK and stay queryable. */
    @Transactional
    fun delete(id: UUID) {
        val job = get(id)
        job.deleted = true
        job.enabled = false
        job.nextRunAt = null
        jobs.save(job)
        log.info("Soft-deleted job '{}' ({})", job.name, job.id)
    }

    @Transactional
    fun setEnabled(id: UUID, enabled: Boolean): Job {
        val job = get(id)
        job.enabled = enabled
        // Re-enabling recomputes from now, so a job disabled for a week does not wake up
        // owing a week of fire times.
        job.nextRunAt = if (enabled) nextFireTime(job) else null
        return jobs.save(job)
    }

    /** Claims and dispatches an immediate run, bypassing the schedule. */
    fun triggerNow(id: UUID): ClaimedRun {
        get(id)
        val claimed = claimService.claimManualRun(id)
            ?: throw IllegalStateException("Could not claim a manual run for job $id; try again")
        dispatcher.submit(claimed)
        return claimed
    }

    private fun nextFireTime(job: Job) =
        triggerCalculator.nextFireTime(job.cronExpression, ZoneId.of(job.timezone), clock.instant())

    private fun resolveZone(timezone: String?): ZoneId {
        val value = timezone?.trim().orEmpty().ifEmpty { "UTC" }
        return try {
            ZoneId.of(value)
        } catch (e: Exception) {
            throw InvalidRequestException("Unknown timezone '$value'")
        }
    }
}

class JobNotFoundException(id: UUID) : RuntimeException("Job $id not found")

class InvalidRequestException(message: String) : RuntimeException(message)
