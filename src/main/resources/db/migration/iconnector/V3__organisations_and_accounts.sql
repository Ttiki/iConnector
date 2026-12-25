CREATE TABLE iconnector.collection_organisations
(
    id         text PRIMARY KEY,
    name       text        NOT NULL
        CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- Preserve ownership of datasets created before this migration.
INSERT INTO iconnector.collection_organisations (id, name)
SELECT DISTINCT organisation_id, organisation_id
FROM iconnector.dataset_forms;

ALTER TABLE iconnector.dataset_forms
    ADD CONSTRAINT dataset_forms_organisation_fk
        FOREIGN KEY (organisation_id)
            REFERENCES iconnector.collection_organisations (id);

CREATE TABLE iconnector.collection_accounts
(
    username        text PRIMARY KEY,
    password_hash   text        NOT NULL,
    organisation_id text        NOT NULL
        REFERENCES iconnector.collection_organisations (id),
    administrator   boolean     NOT NULL DEFAULT false,
    created_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (username = lower(username))
);

-- The singleton row serialises concurrent first-install requests.
CREATE TABLE iconnector.collection_installation
(
    id                             integer PRIMARY KEY CHECK (id = 1),
    administrative_organisation_id text
        REFERENCES iconnector.collection_organisations (id)
);

INSERT INTO iconnector.collection_installation (id)
VALUES (1);