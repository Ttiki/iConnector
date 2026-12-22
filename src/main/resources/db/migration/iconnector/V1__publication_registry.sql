CREATE TABLE iconnector.programmes
(
    programme_id VARCHAR(64) PRIMARY KEY,
    display_name VARCHAR(160) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE iconnector.model_versions
(
    programme_id  VARCHAR(64) NOT NULL
        REFERENCES iconnector.programmes (programme_id),

    model_version VARCHAR(64) NOT NULL
        CHECK (model_version ~ '^[0-9a-f]{64}$'
) ,

    xml_source BYTEA NOT NULL
        CHECK (octet_length(xml_source) BETWEEN 1 AND 2000000),

    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),

    PRIMARY KEY (programme_id, model_version)
);

CREATE TABLE iconnector.publication_jobs
(
    job_id           UUID PRIMARY KEY,
    job_order        BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,

    programme_id     VARCHAR(64)  NOT NULL,
    model_version    VARCHAR(64)  NOT NULL,
    programme_name   VARCHAR(160) NOT NULL,

    target           VARCHAR(64)  NOT NULL,
    contract_version INTEGER      NOT NULL,

    status           VARCHAR(16)  NOT NULL DEFAULT 'QUEUED'
        CHECK (
            status IN (
                       'QUEUED',
                       'RUNNING',
                       'SUCCEEDED',
                       'FAILED',
                       'SUPERSEDED'
                )
            ),

    attempts         INTEGER      NOT NULL DEFAULT 0
        CHECK (attempts >= 0),

    max_attempts     INTEGER      NOT NULL DEFAULT 5
        CHECK (max_attempts > 0),

    available_at     TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp(),

    claim_token      UUID,
    lease_until      TIMESTAMPTZ,

    last_error_code  VARCHAR(80),

    created_at       TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp(),
    finished_at      TIMESTAMPTZ,

    FOREIGN KEY (programme_id, model_version)
        REFERENCES iconnector.model_versions (
                                              programme_id,
                                              model_version
            ),

    UNIQUE (
            programme_id,
            model_version,
            programme_name,
            target,
            contract_version
        ),

    CHECK (attempts <= max_attempts),

    CHECK (
        (status = 'RUNNING') = (claim_token IS NOT NULL)
        ),

    CHECK (
        (status = 'RUNNING') = (lease_until IS NOT NULL)
        ),

    CHECK (
        (status IN ('SUCCEEDED', 'FAILED', 'SUPERSEDED'))
            = (finished_at IS NOT NULL)
        )
);

CREATE INDEX publication_jobs_ready
    ON iconnector.publication_jobs (target, job_order) WHERE status IN ('QUEUED', 'RUNNING');

CREATE INDEX publication_jobs_programme
    ON iconnector.publication_jobs (
                                    programme_id,
                                    target,
                                    job_order
        );