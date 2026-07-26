package com.example.jobscheduler.web

import com.example.jobscheduler.command.UnknownJobTypeException
import com.example.jobscheduler.service.InvalidRequestException
import com.example.jobscheduler.service.JobNotFoundException
import com.example.jobscheduler.service.RunNotFoundException
import com.example.jobscheduler.trigger.InvalidTriggerExpressionException
import com.fasterxml.jackson.core.JsonProcessingException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/**
 * Maps domain failures onto status codes so callers can distinguish "you sent something
 * invalid" from "the scheduler is broken". Uses RFC 7807 problem details.
 */
@RestControllerAdvice
class ApiExceptionHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(JobNotFoundException::class, RunNotFoundException::class)
    fun notFound(e: RuntimeException): ProblemDetail = problem(HttpStatus.NOT_FOUND, "Not found", e.message)

    @ExceptionHandler(
        InvalidTriggerExpressionException::class,
        UnknownJobTypeException::class,
        InvalidRequestException::class,
        IllegalArgumentException::class,
        JsonProcessingException::class,
    )
    fun badRequest(e: Exception): ProblemDetail = problem(HttpStatus.BAD_REQUEST, "Invalid request", e.message)

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun validationFailed(e: MethodArgumentNotValidException): ProblemDetail {
        val fields = e.bindingResult.fieldErrors.associate { it.field to (it.defaultMessage ?: "is invalid") }
        return problem(HttpStatus.BAD_REQUEST, "Validation failed", "Invalid fields: ${fields.keys}").apply {
            setProperty("fields", fields)
        }
    }

    /** Two concurrent edits of the same job; the caller should re-read and retry. */
    @ExceptionHandler(ObjectOptimisticLockingFailureException::class)
    fun conflict(e: ObjectOptimisticLockingFailureException): ProblemDetail =
        problem(HttpStatus.CONFLICT, "Concurrent modification", "The job was modified by another request; retry")

    @ExceptionHandler(Exception::class)
    fun unexpected(e: Exception): ProblemDetail {
        log.error("Unhandled exception", e)
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error", "Unexpected error")
    }

    private fun problem(status: HttpStatus, title: String, detail: String?): ProblemDetail =
        ProblemDetail.forStatus(status).apply {
            this.title = title
            this.detail = detail ?: title
        }
}
