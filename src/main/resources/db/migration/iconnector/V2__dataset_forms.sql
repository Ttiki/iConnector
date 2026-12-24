CREATE TABLE iconnector.dataset_forms
(
    id              uuid PRIMARY KEY,
    organisation_id text        NOT NULL,
    draft           jsonb       NOT NULL,
    draft_revision  integer     NOT NULL DEFAULT 1
        CHECK (draft_revision > 0),
    created_by      text        NOT NULL,
    updated_by      text        NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at      timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX dataset_forms_organisation
    ON iconnector.dataset_forms (organisation_id);

CREATE TABLE iconnector.dataset_form_versions
(
    dataset_id      uuid        NOT NULL
        REFERENCES iconnector.dataset_forms (id),
    version         integer     NOT NULL CHECK (version > 0),
    source_revision integer     NOT NULL CHECK (source_revision > 0),
    definition      jsonb       NOT NULL,
    table_name      text        NOT NULL UNIQUE,
    published_by    text        NOT NULL,
    published_at    timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (dataset_id, version),
    UNIQUE (dataset_id, source_revision)
);