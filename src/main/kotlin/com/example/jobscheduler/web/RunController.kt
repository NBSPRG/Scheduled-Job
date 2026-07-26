package com.example.jobscheduler.web

import com.example.jobscheduler.domain.RunStatus
import com.example.jobscheduler.service.RunQueryService
import com.example.jobscheduler.web.dto.JobRunResponse
import com.example.jobscheduler.web.dto.PageResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Fleet-wide run history: "what failed today", across all jobs. */
@RestController
@RequestMapping("/runs")
class RunController(private val runQueryService: RunQueryService) {

    @GetMapping
    fun list(
        @RequestParam(required = false) status: RunStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): PageResponse<JobRunResponse> =
        PageResponse.of(runQueryService.runs(status, pageRequest(page, size))) { JobRunResponse.from(it) }

    @GetMapping("/{id}")
    fun get(@PathVariable id: UUID): JobRunResponse = JobRunResponse.from(runQueryService.get(id))
}
