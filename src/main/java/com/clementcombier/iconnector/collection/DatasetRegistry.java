package com.clementcombier.iconnector.collection;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

/** Stores organisation-owned drafts and publishes immutable schemas with data tables. */
@Service
@Profile("postgres")
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class DatasetRegistry {
    private final DataSource dataSource;
    private final ObjectMapper json;
    private final String schema;

    public DatasetRegistry(
            DataSource dataSource,
            ObjectMapper json,
            @Value("${iconnector.hop.target-schema:lake}") String schema
    ) {
        if (!schema.matches("[a-z][a-z0-9_]{0,62}")) {
            throw new IllegalArgumentException(
                    "Invalid collection database schema."
            );
        }

        this.dataSource = dataSource;
        this.json = json;
        this.schema = schema;
    }

    public record Summary(
            UUID id,
            String name,
            int revision,
            int publishedVersion,
            int publishedRevision,
            Instant updatedAt
    ) {}

    public record Version(
            int version,
            int sourceRevision,
            String tableName,
            String publishedBy,
            Instant publishedAt
    ) {}

    public record Detail(
            Summary dataset,
            DatasetSchema draft,
            List<Version> versions
    ) {}

    public record Published(
            UUID datasetId,
            Version version,
            DatasetSchema definition
    ) {}

    public static class NotFound extends RuntimeException {
        public NotFound() {
            super("Dataset not found in your organisation.");
        }
    }

    private static final String SUMMARY = """
            SELECT d.id, d.draft, d.draft_revision, d.updated_at,
                   COALESCE(v.version, 0) AS published_version,
                   COALESCE(v.source_revision, 0) AS published_revision
            FROM iconnector.dataset_forms d
            LEFT JOIN LATERAL (
                SELECT version, source_revision
                FROM iconnector.dataset_form_versions
                WHERE dataset_id = d.id
                ORDER BY version DESC
                LIMIT 1
            ) v ON true
            """;

    public List<Summary> list(String organisation) throws SQLException {
        String sql = SUMMARY + """
                 WHERE organisation_id = ?
                 ORDER BY d.updated_at DESC
                 LIMIT 200
                """;

        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement(sql)) {
            query.setString(1, organisation);

            var result = new ArrayList<Summary>();

            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    result.add(summary(rows));
                }
            }

            return List.copyOf(result);
        }
    }

    public Detail get(String organisation, UUID id) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return detail(connection, organisation, id);
        }
    }

    public Detail create(
            String organisation,
            String actor,
            DatasetSchema definition
    ) throws SQLException {
        UUID id = UUID.randomUUID();

        String sql = """
                INSERT INTO iconnector.dataset_forms
                    (id, organisation_id, draft, created_by, updated_by)
                VALUES (?, ?, ?::jsonb, ?, ?)
                """;

        try (var connection = dataSource.getConnection();
             var insert = connection.prepareStatement(sql)) {
            insert.setObject(1, id);
            insert.setString(2, organisation);
            insert.setString(3, json.writeValueAsString(definition));
            insert.setString(4, actor);
            insert.setString(5, actor);
            insert.executeUpdate();

            return detail(connection, organisation, id);
        }
    }

    /** Uses the revision to prevent one editor from overwriting another's changes. */
    public Detail save(
            String organisation,
            String actor,
            UUID id,
            int revision,
            DatasetSchema definition
    ) throws SQLException {
        if (revision < 1) {
            throw new IllegalArgumentException(
                    "A draft revision is required."
            );
        }

        String sql = """
                UPDATE iconnector.dataset_forms
                SET draft_revision = draft_revision
                        + CASE WHEN draft = ?::jsonb THEN 0 ELSE 1 END,
                    draft = ?::jsonb,
                    updated_by = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                  AND organisation_id = ?
                  AND draft_revision = ?
                """;

        try (var connection = dataSource.getConnection();
             var update = connection.prepareStatement(sql)) {
            update.setString(1, json.writeValueAsString(definition));
            update.setString(2, json.writeValueAsString(definition));
            update.setString(3, actor);
            update.setObject(4, id);
            update.setString(5, organisation);
            update.setInt(6, revision);

            if (update.executeUpdate() == 0) {
                detail(connection, organisation, id);

                throw new IllegalStateException(
                        "This draft has changed. Reload it before saving."
                );
            }

            return detail(connection, organisation, id);
        }
    }

    /** Commits the immutable version and its physical table together. */
    public Published publish(
            String organisation,
            String actor,
            UUID id,
            int revision
    ) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);

            try {
                DatasetSchema definition;

                String lockSql = """
                        SELECT draft, draft_revision
                        FROM iconnector.dataset_forms
                        WHERE id = ? AND organisation_id = ?
                        FOR UPDATE
                        """;

                try (var lock = connection.prepareStatement(lockSql)) {
                    lock.setObject(1, id);
                    lock.setString(2, organisation);

                    try (var rows = lock.executeQuery()) {
                        if (!rows.next()) {
                            throw new NotFound();
                        }

                        if (rows.getInt("draft_revision") != revision) {
                            throw new IllegalStateException(
                                    "This draft has changed. "
                                            + "Reload it before publishing."
                            );
                        }

                        definition = read(rows.getString("draft"));
                    }
                }

                // Repeated requests reuse the version already published.
                String existingSql = """
                        SELECT *
                        FROM iconnector.dataset_form_versions
                        WHERE dataset_id = ? AND source_revision = ?
                        """;

                try (var query = connection.prepareStatement(existingSql)) {
                    query.setObject(1, id);
                    query.setInt(2, revision);

                    try (var rows = query.executeQuery()) {
                        if (rows.next()) {
                            var existing = new Published(
                                    id,
                                    version(rows),
                                    read(rows.getString("definition"))
                            );

                            connection.commit();
                            return existing;
                        }
                    }
                }

                int number;

                String nextVersionSql = """
                        SELECT COALESCE(MAX(version), 0) + 1
                        FROM iconnector.dataset_form_versions
                        WHERE dataset_id = ?
                        """;

                try (var query = connection.prepareStatement(nextVersionSql)) {
                    query.setObject(1, id);

                    try (var rows = query.executeQuery()) {
                        rows.next();
                        number = rows.getInt(1);
                    }
                }

                String table = "form_"
                        + id.toString().replace("-", "")
                        + "_v"
                        + number;

                try (var statement = connection.createStatement()) {
                    statement.execute(createSql(table, definition));
                }

                String insertSql = """
                        INSERT INTO iconnector.dataset_form_versions
                            (dataset_id, version, source_revision,
                             definition, table_name, published_by)
                        VALUES (?, ?, ?, ?::jsonb, ?, ?)
                        RETURNING *
                        """;

                try (var insert = connection.prepareStatement(insertSql)) {
                    insert.setObject(1, id);
                    insert.setInt(2, number);
                    insert.setInt(3, revision);
                    insert.setString(4, json.writeValueAsString(definition));
                    insert.setString(5, schema + "." + table);
                    insert.setString(6, actor);

                    try (var rows = insert.executeQuery()) {
                        rows.next();

                        var result = new Published(
                                id,
                                version(rows),
                                definition
                        );

                        connection.commit();
                        return result;
                    }
                }
            } catch (SQLException | RuntimeException error) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    error.addSuppressed(rollback);
                }

                throw error;
            }
        }
    }

    public Published published(
            String organisation,
            UUID id,
            int number
    ) throws SQLException {
        String sql = """
                SELECT v.*
                FROM iconnector.dataset_form_versions v
                JOIN iconnector.dataset_forms d ON d.id = v.dataset_id
                WHERE d.id = ?
                  AND d.organisation_id = ?
                  AND v.version = ?
                """;

        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement(sql)) {
            query.setObject(1, id);
            query.setString(2, organisation);
            query.setInt(3, number);

            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new NotFound();
                }

                return new Published(
                        id,
                        version(rows),
                        read(rows.getString("definition"))
                );
            }
        }
    }

    private Detail detail(
            Connection connection,
            String organisation,
            UUID id
    ) throws SQLException {
        Summary summary;
        DatasetSchema draft;

        String sql = SUMMARY + " WHERE d.id = ? AND organisation_id = ?";

        try (var query = connection.prepareStatement(sql)) {
            query.setObject(1, id);
            query.setString(2, organisation);

            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new NotFound();
                }

                summary = summary(rows);
                draft = read(rows.getString("draft"));
            }
        }

        var versions = new ArrayList<Version>();

        String versionsSql = """
                SELECT *
                FROM iconnector.dataset_form_versions
                WHERE dataset_id = ?
                ORDER BY version DESC
                """;

        try (var query = connection.prepareStatement(versionsSql)) {
            query.setObject(1, id);

            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    versions.add(version(rows));
                }
            }
        }

        return new Detail(summary, draft, List.copyOf(versions));
    }

    private DatasetSchema read(String value) {
        return json.readValue(value, DatasetSchema.class);
    }

    private Summary summary(ResultSet rows) throws SQLException {
        return new Summary(
                rows.getObject("id", UUID.class),
                read(rows.getString("draft")).name(),
                rows.getInt("draft_revision"),
                rows.getInt("published_version"),
                rows.getInt("published_revision"),
                rows.getTimestamp("updated_at").toInstant()
        );
    }

    private Version version(ResultSet rows) throws SQLException {
        return new Version(
                rows.getInt("version"),
                rows.getInt("source_revision"),
                rows.getString("table_name"),
                rows.getString("published_by"),
                rows.getTimestamp("published_at").toInstant()
        );
    }

    private String createSql(String table, DatasetSchema definition) {
        var columns = new ArrayList<String>(List.of(
                "\"_organisation_id\" text NOT NULL",
                "\"_programme_id\" text NOT NULL",
                "\"_schema_version\" integer NOT NULL",
                "\"_submitted_by\" text NOT NULL",
                "\"_submitted_at\" timestamptz NOT NULL "
                        + "DEFAULT clock_timestamp()"
        ));

        for (var field : definition.fields()) {
            columns.add(
                    quote(field.id())
                            + " "
                            + field.sqlType()
                            + (field.required() ? " NOT NULL" : "")
            );
        }

        var keys = new ArrayList<String>(
                List.of("_organisation_id", "_programme_id")
        );

        definition.fields().stream()
                .filter(DatasetSchema.Field::key)
                .map(DatasetSchema.Field::id)
                .forEach(keys::add);

        columns.add(
                "PRIMARY KEY ("
                        + keys.stream()
                        .map(DatasetRegistry::quote)
                        .collect(Collectors.joining(", "))
                        + ")"
        );

        return "CREATE SCHEMA IF NOT EXISTS "
                + quote(schema)
                + ";\nCREATE TABLE "
                + quote(schema)
                + "."
                + quote(table)
                + " (\n  "
                + String.join(",\n  ", columns)
                + "\n)";
    }

    private static String quote(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}