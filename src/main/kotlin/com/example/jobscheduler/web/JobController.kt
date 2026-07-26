package com.example.jobscheduler.web

import com.example.jobscheduler.command.JobCommandFactory
import com.example.jobscheduler.domain.Job
import com.example.jobscheduler.service.JobService
import com.example.jobscheduler.service.RunQueryService
import com.example.jobscheduler.web.dto.CreateJobRequest
import com.example.jobscheduler.web.dto.JobResponse
import com.example.jobscheduler.web.dto.JobRunResponse
import com.example.jobscheduler.web.dto.PageResponse
import com.example.jobscheduler.web.dto.SetEnabledRequest
import com.example.jobscheduler.web.dto.UpdateJobRequest
import jakarta.validation.Valid
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID

@RestController
@RequestMapping("/jobs")
class JobController(
    private val jobService: JobService,
    private val runQueryService: RunQueryService,
    private val commandFactory: JobCommandFactory,
) {
    @PostMapping
    fun create(@Valid @RequestBody request: CreateJobRequest): ResponseEntity<JobResponse> {
        val job = jobService.create(request)
        val location = UriComponentsBuilder.fromPath("/jobs/{id}").buildAndExpand(job.id).toUri()
        return ResponseEntity.created(location).body(job.toResponse())
    }

    @GetMapping
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): PageResponse<JobResponse> =
        PageResponse.of(jobService.list(pageRequest(page, size))) { it.toResponse() }

    @GetMapping("/{id}")
    fun get(@PathVariable id: UUID): JobResponse = jobService.get(id).toResponse()

    @PutMapping("/{id}")
    fun update(@PathVariable id: UUID, @Valid @RequestBody request: UpdateJobRequest): JobResponse =
        jobService.update(id, request).toResponse()

    @DeleteMapping("/{id}")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@PathVariable id: UUID) = jobService.delete(id)

    @PatchMapping("/{id}/enable")
    fun setEnabled(@PathVariable id: UUID, @RequestBody request: SetEnabledRequest): JobResponse =
        jobService.setEnabled(id, request.enabled).toResponse()

    @GetMapping("/{id}/runs")
    fun runs(
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): PageResponse<JobRunResponse> =
        PageResponse.of(runQueryService.runsForJob(id, pageRequest(page, size))) { JobRunResponse.from(it) }

    /**
     * Fire-and-forget: responds 202 with the claimed run, which the caller can then poll
     * via `/runs/{id}`. Returning only when the job finished would couple the HTTP timeout
     * to the job's timeout.
     */
    @PostMapping("/{id}/trigger")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.ACCEPTED)
    fun trigger(@PathVariable id: UUID): JobRunResponse =
        JobRunResponse.from(jobService.triggerNow(id))

    private fun Job.toResponse() = JobResponse.from(this, commandFactory.parsePayload(payload))
}

internal fun pageRequest(page: Int, size: Int): PageRequest {
    require(page >= 0) { "page must not be negative" }
    require(size in 1..200) { "size must be between 1 and 200" }
    return PageRequest.of(page, size)
}
