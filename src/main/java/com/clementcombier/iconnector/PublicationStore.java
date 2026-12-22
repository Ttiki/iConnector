package com.clementcombier.iconnector;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import java.time.Instant;
import java.time.OffsetDateTime;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

/** Stores XML versions and manages a durable, leased publication queue. */
public class PublicationStore {

    private static final String TARGET = "mediawiki";
    private static final int CONTRACT_VERSION = 1;
    private static final int LEASE_SECONDS = 120;

    private final DataSource dataSource;
    private final PublicationPlanner planner;

    public PublicationStore(
            DataSource dataSource,
            PublicationPlanner planner
    ) {
        this.dataSource = dataSource;
        this.planner = planner;
    }

    public record Job(
            UUID id,
            long sequence,
            String programmeId,
            String programmeName,
            String modelVersion,
            String target,
            String status,
            int attempts,
            int maxAttempts,
            String lastErrorCode,
            Instant createdAt,
            Instant updatedAt,
            Instant finishedAt
    ) {}

    public record Submission(boolean created, Job job) {}

    public record Claim(Job job, UUID token, byte[] xml) {
        public Claim {
            xml = xml.clone();
        }

        @Override
        public byte[] xml() {
            return xml.clone();
        }
    }

    /** Commits the programme, original XML and publication request together. */
    public Submission submit(
            String programmeId,
            String name,
            byte[] source
    ) throws SQLException {

        byte[] xml = source.clone();
        var preview = planner.preview(programmeId, name, xml);

        return transaction(connection -> {
            execute(connection, """
                    INSERT INTO iconnector.programmes
                        (programme_id, display_name)
                    VALUES (?, ?)
                    ON CONFLICT (programme_id) DO NOTHING
                    """, programmeId, name);

            // This row serializes submissions and retries for the programme.
            query(connection, """
                    SELECT programme_id
                    FROM iconnector.programmes
                    WHERE programme_id = ?
                    FOR UPDATE
                    """, row -> row.getString(1), programmeId);

            execute(connection, """
                    INSERT INTO iconnector.model_versions
                        (programme_id, model_version, xml_source)
                    VALUES (?, ?, ?)
                    ON CONFLICT (programme_id, model_version)
                    DO NOTHING
                    """, programmeId, preview.modelVersion(), xml);

            var inserted = query(connection, """
                    INSERT INTO iconnector.publication_jobs (
                        job_id,
                        programme_id,
                        model_version,
                        programme_name,
                        target,
                        contract_version
                    )
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (
                        programme_id,
                        model_version,
                        programme_name,
                        target,
                        contract_version
                    )
                    DO NOTHING
                    RETURNING *
                    """,
                    PublicationStore::job,
                    UUID.randomUUID(),
                    programmeId,
                    preview.modelVersion(),
                    name,
                    TARGET,
                    CONTRACT_VERSION
            );

            if (inserted.isEmpty()) {
                Job existing = query(connection, """
                        SELECT *
                        FROM iconnector.publication_jobs
                        WHERE programme_id = ?
                          AND model_version = ?
                          AND programme_name = ?
                          AND target = ?
                          AND contract_version = ?
                        """,
                        PublicationStore::job,
                        programmeId,
                        preview.modelVersion(),
                        name,
                        TARGET,
                        CONTRACT_VERSION
                ).get(0);

                return new Submission(false, existing);
            }

            Job created = inserted.get(0);

            execute(connection, """
                    UPDATE iconnector.programmes
                    SET display_name = ?,
                        updated_at = clock_timestamp()
                    WHERE programme_id = ?
                    """, name, programmeId);

            execute(connection, """
                    UPDATE iconnector.publication_jobs
                    SET status = 'SUPERSEDED',
                        finished_at = clock_timestamp(),
                        updated_at = clock_timestamp()
                    WHERE programme_id = ?
                      AND target = ?
                      AND job_order < ?
                      AND status IN ('QUEUED', 'FAILED')
                    """, programmeId, TARGET, created.sequence());

            return new Submission(true, created);
        });
    }

    public Optional<Job> find(UUID id) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return query(connection, """
                    SELECT *
                    FROM iconnector.publication_jobs
                    WHERE job_id = ?
                    """, PublicationStore::job, id)
                    .stream()
                    .findFirst();
        }
    }

    public List<Job> recent(int limit) throws SQLException {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException(
                    "limit must be 1–100."
            );
        }

        try (var connection = dataSource.getConnection()) {
            return query(connection, """
                    SELECT *
                    FROM iconnector.publication_jobs
                    ORDER BY job_order DESC
                    LIMIT ?
                    """, PublicationStore::job, limit);
        }
    }

    public Optional<byte[]> xml(
            String programmeId,
            String version
    ) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return query(connection, """
                    SELECT xml_source
                    FROM iconnector.model_versions
                    WHERE programme_id = ?
                      AND model_version = ?
                    """,
                    row -> row.getBytes("xml_source"),
                    programmeId,
                    version
            ).stream().findFirst();
        }
    }

    /** Reopens the latest failed request, retaining its attempt history. */
    public Optional<Job> retry(UUID id) throws SQLException {
        return transaction(connection -> {
            var programme = query(connection, """
                    SELECT p.programme_id
                    FROM iconnector.programmes p
                    JOIN iconnector.publication_jobs j
                      ON j.programme_id = p.programme_id
                    WHERE j.job_id = ?
                    FOR UPDATE OF p
                    """, row -> row.getString(1), id);

            if (programme.isEmpty()) {
                return Optional.empty();
            }

            return query(connection, """
                    UPDATE iconnector.publication_jobs j
                    SET status = 'QUEUED',
                        max_attempts = attempts + 5,
                        available_at = clock_timestamp(),
                        finished_at = NULL,
                        updated_at = clock_timestamp()
                    WHERE job_id = ?
                      AND status = 'FAILED'
                      AND NOT EXISTS (
                          SELECT 1
                          FROM iconnector.publication_jobs newer
                          WHERE newer.programme_id = j.programme_id
                            AND newer.target = j.target
                            AND newer.job_order > j.job_order
                      )
                    RETURNING j.*
                    """, PublicationStore::job, id)
                    .stream()
                    .findFirst();
        });
    }

    /** Claims one request; this bus version processes one publication at a time. */
    public Optional<Claim> claimNext() throws SQLException {
        return transaction(connection -> {
            boolean locked = query(connection, """
                    SELECT pg_try_advisory_xact_lock(
                        hashtext('iconnector.publications')
                    )
                    """, row -> row.getBoolean(1)).get(0);

            if (!locked) {
                return Optional.empty();
            }

            execute(connection, """
                    UPDATE iconnector.publication_jobs j
                    SET status = 'SUPERSEDED',
                        finished_at = clock_timestamp(),
                        updated_at = clock_timestamp()
                    WHERE status = 'QUEUED'
                      AND EXISTS (
                          SELECT 1
                          FROM iconnector.publication_jobs newer
                          WHERE newer.programme_id = j.programme_id
                            AND newer.target = j.target
                            AND newer.job_order > j.job_order
                      )
                    """);

            execute(connection, """
                    UPDATE iconnector.publication_jobs j
                    SET status = CASE
                            WHEN attempts >= max_attempts
                                THEN 'FAILED'
                            ELSE 'SUPERSEDED'
                        END,
                        claim_token = NULL,
                        lease_until = NULL,
                        last_error_code = 'LEASE_EXPIRED',
                        finished_at = clock_timestamp(),
                        updated_at = clock_timestamp()
                    WHERE status = 'RUNNING'
                      AND lease_until <= clock_timestamp()
                      AND (
                          attempts >= max_attempts
                          OR EXISTS (
                              SELECT 1
                              FROM iconnector.publication_jobs newer
                              WHERE newer.programme_id = j.programme_id
                                AND newer.target = j.target
                                AND newer.job_order > j.job_order
                          )
                      )
                    """);

            var active = query(connection, """
                    SELECT job_id
                    FROM iconnector.publication_jobs
                    WHERE status = 'RUNNING'
                      AND lease_until > clock_timestamp()
                    LIMIT 1
                    """, row -> row.getObject(1, UUID.class));

            if (!active.isEmpty()) {
                return Optional.empty();
            }

            UUID token = UUID.randomUUID();

            var claimed = query(connection, """
                    WITH candidate AS (
                        SELECT job_id
                        FROM iconnector.publication_jobs
                        WHERE target = ?
                          AND contract_version = ?
                          AND attempts < max_attempts
                          AND (
                              (
                                  status = 'QUEUED'
                                  AND available_at <= clock_timestamp()
                              )
                              OR (
                                  status = 'RUNNING'
                                  AND lease_until <= clock_timestamp()
                              )
                          )
                        ORDER BY job_order
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED
                    )
                    UPDATE iconnector.publication_jobs j
                    SET status = 'RUNNING',
                        attempts = attempts + 1,
                        claim_token = ?,
                        lease_until = clock_timestamp()
                            + (? * INTERVAL '1 second'),
                        updated_at = clock_timestamp()
                    FROM candidate c
                    WHERE j.job_id = c.job_id
                    RETURNING j.*
                    """,
                    PublicationStore::job,
                    TARGET,
                    CONTRACT_VERSION,
                    token,
                    LEASE_SECONDS
            );

            if (claimed.isEmpty()) {
                return Optional.empty();
            }

            Job claimedJob = claimed.get(0);

            byte[] xml = query(connection, """
                    SELECT xml_source
                    FROM iconnector.model_versions
                    WHERE programme_id = ?
                      AND model_version = ?
                    """,
                    row -> row.getBytes(1),
                    claimedJob.programmeId(),
                    claimedJob.modelVersion()
            ).get(0);

            return Optional.of(
                    new Claim(claimedJob, token, xml)
            );
        });
    }

    public boolean renew(Claim claim) throws SQLException {
        return changeClaim(claim, """
                UPDATE iconnector.publication_jobs
                SET lease_until = clock_timestamp()
                        + INTERVAL '120 seconds',
                    updated_at = clock_timestamp()
                WHERE job_id = ?
                  AND claim_token = ?
                  AND status = 'RUNNING'
                  AND lease_until > clock_timestamp()
                """);
    }

    public boolean complete(Claim claim) throws SQLException {
        return changeClaim(claim, """
                UPDATE iconnector.publication_jobs
                SET status = 'SUCCEEDED',
                    claim_token = NULL,
                    lease_until = NULL,
                    last_error_code = NULL,
                    finished_at = clock_timestamp(),
                    updated_at = clock_timestamp()
                WHERE job_id = ?
                  AND claim_token = ?
                  AND status = 'RUNNING'
                  AND lease_until > clock_timestamp()
                """);
    }

    /** Schedules another attempt or records a terminal failure. */
    public boolean fail(
            Claim claim,
            String errorCode
    ) throws SQLException {

        if (errorCode == null
                || !errorCode.matches("[A-Z0-9_]{1,80}")) {
            throw new IllegalArgumentException(
                    "Supply an uppercase error code of 1–80 characters."
            );
        }

        try (var connection = dataSource.getConnection()) {
            return execute(connection, """
                    UPDATE iconnector.publication_jobs
                    SET status = CASE
                            WHEN attempts >= max_attempts
                                THEN 'FAILED'
                            ELSE 'QUEUED'
                        END,
                        finished_at = CASE
                            WHEN attempts >= max_attempts
                                THEN clock_timestamp()
                            ELSE NULL
                        END,
                        available_at = clock_timestamp()
                            + INTERVAL '30 seconds',
                        claim_token = NULL,
                        lease_until = NULL,
                        last_error_code = ?,
                        updated_at = clock_timestamp()
                    WHERE job_id = ?
                      AND claim_token = ?
                      AND status = 'RUNNING'
                      AND lease_until > clock_timestamp()
                    """,
                    errorCode,
                    claim.job().id(),
                    claim.token()
            ) == 1;
        }
    }

    private boolean changeClaim(
            Claim claim,
            String sql
    ) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return execute(
                    connection,
                    sql,
                    claim.job().id(),
                    claim.token()
            ) == 1;
        }
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    private interface Mapper<T> {
        T read(ResultSet row) throws SQLException;
    }

    private <T> T transaction(Work<T> work) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);

            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }

                throw failure;
            }
        }
    }

    private static int execute(
            Connection connection,
            String sql,
            Object... values
    ) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        }
    }

    private static <T> List<T> query(
            Connection connection,
            String sql,
            Mapper<T> mapper,
            Object... values
    ) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);

            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<T>();

                while (rows.next()) {
                    result.add(mapper.read(rows));
                }

                return List.copyOf(result);
            }
        }
    }

    private static void bind(
            PreparedStatement statement,
            Object[] values
    ) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            statement.setObject(i + 1, values[i]);
        }
    }

    private static Instant instant(
            ResultSet row,
            String name
    ) throws SQLException {
        OffsetDateTime value = row.getObject(
                name,
                OffsetDateTime.class
        );

        return value == null ? null : value.toInstant();
    }

    private static Job job(ResultSet row) throws SQLException {
        return new Job(
                row.getObject("job_id", UUID.class),
                row.getLong("job_order"),
                row.getString("programme_id"),
                row.getString("programme_name"),
                row.getString("model_version"),
                row.getString("target"),
                row.getString("status"),
                row.getInt("attempts"),
                row.getInt("max_attempts"),
                row.getString("last_error_code"),
                instant(row, "created_at"),
                instant(row, "updated_at"),
                instant(row, "finished_at")
        );
    }
}