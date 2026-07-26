package com.example.jobscheduler.web

import com.example.jobscheduler.AbstractIntegrationTest
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.delete
import java.time.Duration
import java.util.UUID

@SpringBootTest(properties = ["scheduler.poller-enabled=false"])
@AutoConfigureMockMvc
class JobApiIntegrationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var objectMapper: ObjectMapper

    @Test
    fun `creates a job and precomputes its next fire time`() {
        val response = mockMvc.post("/jobs") {
            contentType = MediaType.APPLICATION_JSON
            content = """
                {
                  "name": "nightly-report",
                  "cronExpression": "0 2 * * *",
                  "timezone": "Asia/Kolkata",
                  "payload": {"type": "simulate", "durationMs": 10},
                  "maxRetries": 2,
                  "timeoutSeconds": 15
                }
            """.trimIndent()
        }.andExpect {
            status { isCreated() }
            header { exists("Location") }
            jsonPath("$.name") { value("nightly-report") }
            jsonPath("$.timezone") { value("Asia/Kolkata") }
            jsonPath("$.enabled") { value(true) }
            jsonPath("$.maxRetries") { value(2) }
            jsonPath("$.payload.type") { value("simulate") }
            jsonPath("$.nextRunAt") { exists() }
        }.andReturn().response.contentAsString

        val id = objectMapper.readTree(response).get("id").asText()
        mockMvc.get("/jobs/$id").andExpect {
            status { isOk() }
            jsonPath("$.id") { value(id) }
        }
    }

    @Test
    fun `rejects a cron expression it cannot schedule`() {
        mockMvc.post("/jobs") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"bad","cronExpression":"not a cron"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.detail") { value(org.hamcrest.Matchers.containsString("not a cron")) }
        }
    }

    @Test
    fun `rejects a payload naming a job type that cannot run`() {
        mockMvc.post("/jobs") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"bad","cronExpression":"0 * * * *","payload":{"type":"teleport"}}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.detail") { value(org.hamcrest.Matchers.containsString("teleport")) }
        }
    }

    @Test
    fun `reports which fields failed validation`() {
        mockMvc.post("/jobs") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"","cronExpression":"0 * * * *","maxRetries":99}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.fields.name") { exists() }
            jsonPath("$.fields.maxRetries") { exists() }
        }
    }

    @Test
    fun `rejects a payload that is not a json object`() {
        mockMvc.post("/jobs") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"bad","cronExpression":"0 * * * *","payload":"just a string"}"""
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `lists jobs with pagination metadata`() {
        repeat(3) { index -> createJob("listed-$index") }

        mockMvc.get("/jobs?page=0&size=2").andExpect {
            status { isOk() }
            jsonPath("$.content.length()") { value(2) }
            jsonPath("$.totalElements") { value(3) }
            jsonPath("$.totalPages") { value(2) }
            jsonPath("$.page") { value(0) }
        }
    }

    @Test
    fun `rejects an unusable page size instead of silently clamping it`() {
        mockMvc.get("/jobs?size=5000").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `recomputes the next fire time when the schedule changes`() {
        val id = createJob("reschedulable", cron = "0 0 1 1 *")
        val before = fetch(id).get("nextRunAt").asText()

        mockMvc.put("/jobs/$id") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"cronExpression":"*/5 * * * *","name":"renamed"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.name") { value("renamed") }
            jsonPath("$.cronExpression") { value("*/5 * * * *") }
        }

        assertThat(fetch(id).get("nextRunAt").asText()).isNotEqualTo(before)
    }

    @Test
    fun `disabling a job clears its next fire time and enabling restores it`() {
        val id = createJob("toggleable")

        mockMvc.patch("/jobs/$id/enable") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled":false}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.enabled") { value(false) }
            jsonPath("$.nextRunAt") { doesNotExist() }
        }

        mockMvc.patch("/jobs/$id/enable") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled":true}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.enabled") { value(true) }
            jsonPath("$.nextRunAt") { exists() }
        }
    }

    @Test
    fun `soft-deletes a job so it disappears from the API but history survives`() {
        val id = createJob("deletable")
        trigger(id)
        awaitRunCount(id, 1)

        mockMvc.delete("/jobs/$id").andExpect { status { isNoContent() } }
        mockMvc.get("/jobs/$id").andExpect { status { isNotFound() } }

        // The run row is still there, with a valid job_id, because the delete was soft.
        val remaining = jdbcTemplate.queryForObject(
            "SELECT count(*) FROM job_runs WHERE job_id = ?::uuid",
            Long::class.java,
            id,
        )
        assertThat(remaining).isEqualTo(1)
    }

    @Test
    fun `returns 404 for an unknown job`() {
        mockMvc.get("/jobs/${UUID.randomUUID()}").andExpect { status { isNotFound() } }
        mockMvc.get("/jobs/${UUID.randomUUID()}/runs").andExpect { status { isNotFound() } }
        mockMvc.get("/runs/${UUID.randomUUID()}").andExpect { status { isNotFound() } }
    }

    @Test
    fun `triggers a run on demand and exposes it in history`() {
        val id = createJob("manually-triggered", payload = """{"type":"simulate","durationMs":10}""")

        val runId = trigger(id)
        awaitRunCount(id, 1)

        mockMvc.get("/jobs/$id/runs").andExpect {
            status { isOk() }
            jsonPath("$.content[0].id") { value(runId) }
            jsonPath("$.content[0].triggerType") { value("MANUAL") }
            jsonPath("$.content[0].status") { value("SUCCESS") }
            jsonPath("$.content[0].durationMs") { exists() }
            jsonPath("$.content[0].executedBy") { exists() }
        }
    }

    @Test
    fun `filters the global run history by status`() {
        val goodId = createJob("healthy", payload = """{"type":"noop"}""")
        val badId = createJob("broken", payload = """{"type":"simulate","failUntilAttempt":99}""")
        trigger(goodId)
        trigger(badId)
        awaitRunCount(goodId, 1)
        awaitRunCount(badId, 1)

        mockMvc.get("/runs?status=FAILED").andExpect {
            status { isOk() }
            jsonPath("$.content.length()") { value(1) }
            jsonPath("$.content[0].jobId") { value(badId) }
            jsonPath("$.content[0].errorMessage") { exists() }
        }
        mockMvc.get("/runs?status=SUCCESS").andExpect {
            status { isOk() }
            jsonPath("$.content[0].jobId") { value(goodId) }
        }
        mockMvc.get("/runs").andExpect {
            status { isOk() }
            jsonPath("$.totalElements") { value(2) }
        }
    }

    private fun createJob(
        name: String,
        cron: String = "0 0 1 1 *",
        payload: String = """{"type":"noop"}""",
    ): String {
        val body = mockMvc.post("/jobs") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"$name","cronExpression":"$cron","payload":$payload,"maxRetries":0}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return objectMapper.readTree(body).get("id").asText()
    }

    private fun trigger(jobId: String): String {
        val body = mockMvc.post("/jobs/$jobId/trigger")
            .andExpect { status { isAccepted() } }
            .andReturn().response.contentAsString
        return objectMapper.readTree(body).get("id").asText()
    }

    private fun fetch(jobId: String) =
        objectMapper.readTree(mockMvc.get("/jobs/$jobId").andReturn().response.contentAsString)

    /** Triggered runs execute on the worker pool, so history is eventually consistent. */
    private fun awaitRunCount(jobId: String, expected: Int) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted {
            val terminal = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM job_runs WHERE job_id = ?::uuid AND status IN ('SUCCESS','FAILED')",
                Long::class.java,
                jobId,
            )
            assertThat(terminal).isEqualTo(expected.toLong())
        }
    }
}
