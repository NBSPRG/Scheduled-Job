package com.example.jobscheduler.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "jobs")
class Job(
    @Id
    var id: UUID = UUID.randomUUID(),

    @Column(nullable = false)
    var name: String = "",

    @Column(name = "cron_expression", nullable = false)
    var cronExpression: String = "",

    @Column(nullable = false)
    var timezone: String = "UTC",

    @Column(nullable = false)
    var enabled: Boolean = true,

    /** Soft delete: run history must survive job deletion without orphaning FKs. */
    @Column(nullable = false)
    var deleted: Boolean = false,

    /** Opaque job definition, interpreted by [com.example.jobscheduler.command.JobCommandFactory]. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    var payload: String = "{}",

    @Column(name = "max_retries", nullable = false)
    var maxRetries: Int = 3,

    @Column(name = "timeout_seconds", nullable = false)
    var timeoutSeconds: Int = 30,

    /** Precomputed next fire time. Null means "will never fire" (disabled/deleted). */
    @Column(name = "next_run_at")
    var nextRunAt: Instant? = null,

    @Column(name = "last_run_at")
    var lastRunAt: Instant? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),
) {
    /** Guards concurrent API updates; the fire-time claim is guarded by the DB, not this. */
    @Version
    @Column(nullable = false)
    var version: Long = 0

    @PreUpdate
    fun touch() {
        updatedAt = Instant.now()
    }
}
