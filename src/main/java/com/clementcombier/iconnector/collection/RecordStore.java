package com.clementcombier.iconnector.collection;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** Saves records into the table belonging to an organisation's published form. */
@Service
@Profile("postgres")
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class RecordStore {
    private final DataSource dataSource;
    private final DatasetRegistry datasets;

    public RecordStore(
            DataSource dataSource,
            DatasetRegistry datasets
    ) {
        this.dataSource = dataSource;
        this.datasets = datasets;
    }

    public record Saved(
            UUID datasetId,
            int version,
            String submittedBy,
            Instant submittedAt
    ) {}

    public static class InvalidRecord extends RuntimeException {
        private final List<RecordValidator.Issue> issues;

        public InvalidRecord(List<RecordValidator.Issue> issues) {
            super("Please correct the highlighted fields.");
            this.issues = List.copyOf(issues);
        }

        public List<RecordValidator.Issue> issues() {
            return issues;
        }
    }

    public static class DuplicateRecord extends RuntimeException {
        public DuplicateRecord() {
            super(
                    "A record with the same record key already exists. "
                            + "No data was replaced."
            );
        }
    }

    public Saved save(
            String organisation,
            String actor,
            UUID datasetId,
            int version,
            Map<String, ?> submitted
    ) throws SQLException {
        var published = datasets.published(
                organisation,
                datasetId,
                version
        );

        var definition = published.definition();
        var checked = RecordValidator.validate(definition, submitted);

        if (!checked.valid()) {
            throw new InvalidRecord(checked.issues());
        }

        String sql = insertSql(published);

        try (var connection = dataSource.getConnection();
             var insert = connection.prepareStatement(sql)) {
            bind(
                    insert,
                    published,
                    organisation,
                    actor,
                    checked.values()
            );

            try (var rows = insert.executeQuery()) {
                rows.next();

                return new Saved(
                        datasetId,
                        version,
                        actor,
                        rows.getTimestamp(1).toInstant()
                );
            }
        } catch (SQLException failure) {
            if ("23505".equals(failure.getSQLState())) {
                throw new DuplicateRecord();
            }

            if ("54000".equals(failure.getSQLState())) {
                var issues = definition.fields().stream()
                        .filter(DatasetSchema.Field::key)
                        .map(field -> new RecordValidator.Issue(
                                field.id(),
                                "The combined record key is too long. "
                                        + "Use shorter identifiers."
                        ))
                        .toList();

                throw new InvalidRecord(issues);
            }

            throw failure;
        }
    }

    /** Shares the insert contract between manual records and CSV batches. */
    static String insertSql(DatasetRegistry.Published published) {
        var columns = new ArrayList<>(List.of(
                "_organisation_id",
                "_programme_id",
                "_schema_version",
                "_submitted_by"
        ));

        published.definition().fields().stream()
                .map(DatasetSchema.Field::id)
                .forEach(columns::add);

        return "INSERT INTO "
                + table(published.version().tableName())
                + " ("
                + columns.stream()
                .map(RecordStore::quote)
                .collect(Collectors.joining(", "))
                + ") VALUES ("
                + String.join(
                ", ",
                Collections.nCopies(columns.size(), "?")
        )
                + ") RETURNING \"_submitted_at\"";
    }

    static void bind(
            PreparedStatement insert,
            DatasetRegistry.Published published,
            String organisation,
            String actor,
            Map<String, Object> values
    ) throws SQLException {
        insert.setString(1, organisation);
        insert.setString(2, published.definition().programmeId());
        insert.setInt(3, published.version().version());
        insert.setString(4, actor);

        int index = 5;

        for (var field : published.definition().fields()) {
            insert.setObject(index++, values.get(field.id()));
        }
    }

    static String table(String name) {
        String[] parts = name.split("\\.", -1);

        if (parts.length != 2
                || !parts[0].matches("[a-z][a-z0-9_]{0,62}")
                || !parts[1].matches(
                "form_[a-f0-9]{32}_v[1-9][0-9]*"
        )) {
            throw new IllegalStateException(
                    "Invalid published table reference."
            );
        }

        return quote(parts[0]) + "." + quote(parts[1]);
    }

    static String quote(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}