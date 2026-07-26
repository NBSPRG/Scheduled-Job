# Job Scheduler Service

A distributed cron-style job scheduler built with Kotlin, Spring Boot 3, and PostgreSQL. Designed to run across multiple replicas with exactly-once-recorded execution semantics, backed by ShedLock and a DB-level unique constraint.

## Prerequisites

- **Java 17+** (project uses Eclipse Temurin 17)
- **Docker** (required for both tests via Testcontainers and the multi-replica demo)

## Running the Project

### Option 1: Docker Compose (recommended for demo)

Starts 1 Postgres + 3 app replicas. No local Java needed.

```bash
docker compose up --build
```

The API is then available at:
- Node 1: http://localhost:8081
- Node 2: http://localhost:8082
- Node 3: http://localhost:8083

All three share a single Postgres instance and coordinate through it. Tail the logs to see only one node claims each fire time.

To stop:

```bash
docker compose down -v
```

### Option 2: Run locally (single node)

Requires a running PostgreSQL instance.

```bash
# Start Postgres (e.g. via Docker)
docker run -d --name scheduler-pg \
  -e POSTGRES_DB=scheduler \
  -e POSTGRES_USER=scheduler \
  -e POSTGRES_PASSWORD=scheduler \
  -p 5432:5432 \
  postgres:16-alpine

# Run the application
./gradlew bootRun
```

The API is available at http://localhost:8080. Flyway will create the schema on first startup.

### Running Tests

```bash
# All tests (unit + integration). Docker must be running for Testcontainers.
./gradlew test

# Only unit tests (no Docker needed)
./gradlew test --tests "*.execution.*" --tests "*.command.*" --tests "*.trigger.*"

# Only integration tests
./gradlew test --tests "*.scheduler.*Integration*" --tests "*.web.*"
```

### Build the JAR

```bash
./gradlew bootJar
# Output: build/libs/job-scheduler-0.1.0.jar

java -jar build/libs/job-scheduler-0.1.0.jar
```

## Architecture

```
+-------------+     +-------------+     +-------------+
|  app-1      |     |  app-2      |     |  app-3      |
|  (node-1)   |     |  (node-2)   |     |  (node-3)   |
+------+------+     +------+------+     +------+------+
       |                   |                   |
       |   every N ms: poll "jobs due to run"  |
       +-------------------+-------------------+
                           |
                  +--------v--------+
                  |   PostgreSQL     |
                  |  jobs, job_runs  |
                  |  shedlock        |
                  +-----------------+
```

A `@Scheduled` poller ticks every N milliseconds. ShedLock ensures only one node executes the tick. The tick queries for jobs with `next_run_at <= now()`, claims each fire time with an atomic `INSERT ... ON CONFLICT DO NOTHING`, advances the schedule, and hands execution to a bounded thread pool.

## API

| Method | Path | Description |
|--------|------|-------------|
| POST | `/jobs` | Create a job |
| GET | `/jobs` | List jobs (paginated) |
| GET | `/jobs/{id}` | Get a job |
| PUT | `/jobs/{id}` | Update a job |
| DELETE | `/jobs/{id}` | Soft-delete a job |
| PATCH | `/jobs/{id}/enable` | Enable or disable |
| GET | `/jobs/{id}/runs` | Run history for a job |
| POST | `/jobs/{id}/trigger` | Manual "run now" |
| GET | `/runs` | Global run history (filter by `?status=FAILED`) |
| GET | `/runs/{id}` | Single run detail |

### Example: create a job

```bash
curl -X POST http://localhost:8081/jobs \
  -H 'Content-Type: application/json' \
  -d '{
    "name": "heartbeat",
    "cronExpression": "*/10 * * * * *",
    "payload": {"type": "noop"},
    "maxRetries": 2,
    "timeoutSeconds": 5
  }'
```

## Idempotency: The Multi-Container Problem

Two layers of defense prevent duplicate execution:

**Layer 1 - ShedLock** prevents concurrent poll ticks across nodes. An atomic `UPDATE shedlock SET lock_until = ... WHERE name = ? AND lock_until <= NOW()` means only one node's update succeeds per tick. The provider uses `usingDbTime()` so Postgres' clock is the single source of truth, eliminating container clock-skew from the correctness argument.

**Layer 2 - Unique index** (`job_runs(job_id, scheduled_for, attempt)`) prevents duplicate claims even if Layer 1 were bypassed. Before executing, the poller does `INSERT ... ON CONFLICT DO NOTHING`; if the insert affects 0 rows, another node already claimed that fire time.

This gives "exactly-once recorded, at-least-once attempted" semantics. True exactly-once *execution* is not achievable without 2PC with the downstream system.

## Retry Mechanism

- Exponential backoff with jitter: `delay = min(maxDelay, base * 2^attempt) + random(0, jitter)`
- Each attempt gets its own `job_runs` row (status `RETRYING`) rather than mutating history
- Per-attempt timeout via a dedicated executor (never blocks the poller thread)
- After `max_retries` exhausted: terminal `FAILED` status, no silent reschedule into the next cron tick

## Design Patterns

| Pattern | Where | Why |
|---------|-------|-----|
| **Strategy** | `TriggerCalculator` / `CronTriggerCalculator` | Swap trigger types (cron, fixed-rate) without touching the scheduler |
| **Template Method** | `JobExecutionTemplate` | Lifecycle (create RUNNING record, execute, record outcome) is fixed; subclasses supply the work |
| **Command** | `JobCommand` / `JobCommandFactory` | Each job's payload deserializes into a command; new job types don't touch scheduler core |
| **Repository** | Spring Data JPA repos + `RunClaimRepository` | Clean separation of persistence; raw JDBC where `ON CONFLICT DO NOTHING` semantics matter |

## Cron Parsing

Uses `cron-utils` with both 5-field UNIX and 6-field Spring (seconds-first) dialects. `next_run_at` is precomputed and indexed, so the poller is a cheap range scan rather than cron math on every tick.

## Testing

| Category | What it proves |
|----------|---------------|
| Unit (cron, backoff, retry, command factory) | Core algorithms work in isolation |
| Integration (Testcontainers + real Postgres) | Jobs fire, retries record correctly, timeouts abort |
| Concurrency (two Spring contexts, one shared DB) | The unique-index guarantee holds under genuine concurrent claims |

## Configuration

Key properties (all overridable via env vars):

```yaml
scheduler:
  poller-enabled: true       # false for read-only replicas
  poll-interval-ms: 5000
  batch-size: 50
  worker-pool-size: 8
  missed-run-policy: SKIP    # or CATCH_UP
  retry:
    base-delay-ms: 500
    max-delay-ms: 30000
    jitter-ms: 250
```

## Known Limitations

- **Clock skew**: ShedLock + `usingDbTime()` removes this within the cluster, but the JVM's `Clock.systemUTC()` is still used for `claimDueRun(now)`. On real multi-host deployments, NTP sync is assumed.
- **Missed runs during downtime**: the `MISSED_RUN_POLICY` setting decides whether to fire immediately on recovery (`CATCH_UP`) or resume from the next tick (`SKIP`). Default is SKIP.
- **Soft-delete**: jobs are soft-deleted so run history FK references remain valid. No hard-delete endpoint exists.
- **No circuit breaker**: a job whose downstream is down will consume all its retries on every tick. Resilience4j integration is noted as future work.
- **No dead-letter queue**: permanently-failed jobs are simply marked FAILED. A human must review and re-trigger.
- **No metrics export**: Micrometer counters for dispatched/succeeded/failed per job type would be the next observability step.

## Tech Stack

| Layer | Choice |
|-------|--------|
| Language/Framework | Kotlin + Spring Boot 3.5 |
| Database | PostgreSQL 16 |
| Cron parsing | cron-utils 9.2.1 |
| Distributed locking | ShedLock 5.16.0 (JDBC provider, DB time) |
| Migrations | Flyway |
| Testing | JUnit 5 + Testcontainers + MockK + Awaitility |
| Containerization | Docker multi-stage + Compose (3 replicas) |
