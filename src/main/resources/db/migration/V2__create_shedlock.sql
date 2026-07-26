-- ShedLock's lock table. Owned by the library at runtime, but created here so the
-- schema is fully versioned and no node ever needs DDL privileges at startup.
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
