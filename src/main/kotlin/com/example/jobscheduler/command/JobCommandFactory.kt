package com.example.jobscheduler.command

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Resolves a job's payload to the [JobCommand] that should run it.
 *
 * Spring injects every [JobCommand] bean on the classpath, so registering a new job type
 * is exactly one new `@Component` — no registry to update, no switch statement to extend.
 */
@Component
class JobCommandFactory(
    commands: List<JobCommand>,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val byType: Map<String, JobCommand> = commands.associateBy { it.type.lowercase() }

    init {
        require(commands.isNotEmpty()) { "No JobCommand implementations found" }
        val duplicates = commands.groupBy { it.type.lowercase() }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "Duplicate JobCommand types: $duplicates" }
        log.info("Registered job command types: {}", byType.keys.sorted())
    }

    val knownTypes: Set<String> get() = byType.keys

    fun parsePayload(payload: String): JsonNode = objectMapper.readTree(payload.ifBlank { "{}" })

    fun resolve(payload: JsonNode): JobCommand {
        val type = payload.get(TYPE_FIELD)?.takeUnless { it.isNull }?.asText()?.lowercase() ?: DEFAULT_TYPE
        return byType[type] ?: throw UnknownJobTypeException(type, byType.keys)
    }

    /** Used on write so an unrunnable payload is rejected at the API boundary. */
    fun validate(payload: String) {
        resolve(parsePayload(payload))
    }

    private companion object {
        const val TYPE_FIELD = "type"
        const val DEFAULT_TYPE = "noop"
    }
}
