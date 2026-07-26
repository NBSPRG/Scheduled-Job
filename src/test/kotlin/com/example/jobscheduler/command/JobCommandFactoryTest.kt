package com.example.jobscheduler.command

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class JobCommandFactoryTest {

    private val objectMapper = ObjectMapper()
    private val factory = JobCommandFactory(
        listOf(NoOpJobCommand(), SimulatedWorkJobCommand(), HttpJobCommand()),
        objectMapper,
    )

    @Test
    fun `dispatches on the payload type`() {
        assertThat(factory.resolve(factory.parsePayload("""{"type":"simulate"}""")))
            .isInstanceOf(SimulatedWorkJobCommand::class.java)
        assertThat(factory.resolve(factory.parsePayload("""{"type":"http","url":"http://x"}""")))
            .isInstanceOf(HttpJobCommand::class.java)
    }

    @Test
    fun `type matching is case insensitive`() {
        assertThat(factory.resolve(factory.parsePayload("""{"type":"SIMULATE"}""")))
            .isInstanceOf(SimulatedWorkJobCommand::class.java)
    }

    @Test
    fun `defaults to noop when the payload names no type`() {
        assertThat(factory.resolve(factory.parsePayload("{}"))).isInstanceOf(NoOpJobCommand::class.java)
        assertThat(factory.resolve(factory.parsePayload(""))).isInstanceOf(NoOpJobCommand::class.java)
        assertThat(factory.resolve(factory.parsePayload("""{"type":null}"""))).isInstanceOf(NoOpJobCommand::class.java)
    }

    @Test
    fun `rejects an unknown type and says what it does know`() {
        assertThatThrownBy { factory.validate("""{"type":"send-carrier-pigeon"}""") }
            .isInstanceOf(UnknownJobTypeException::class.java)
            .hasMessageContaining("send-carrier-pigeon")
            .hasMessageContaining("simulate")
    }

    @Test
    fun `refuses duplicate registrations rather than silently losing one`() {
        assertThatThrownBy { JobCommandFactory(listOf(NoOpJobCommand(), NoOpJobCommand()), objectMapper) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Duplicate")
    }

    @Test
    fun `exposes the registered types`() {
        assertThat(factory.knownTypes).containsExactlyInAnyOrder("noop", "simulate", "http")
    }
}
