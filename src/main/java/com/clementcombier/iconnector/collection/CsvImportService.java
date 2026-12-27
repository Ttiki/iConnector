package com.clementcombier.iconnector.collection;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** Previews CSV without writes and imports a revalidated file in one transaction. */
@Service
@Profile("postgres")
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class CsvImportService {
    private final DataSource dataSource;
    private final DatasetRegistry datasets;

    public CsvImportService(
            DataSource dataSource,
            DatasetRegistry datasets
    ) {
        this.dataSource = dataSource;
        this.datasets = datasets;
    }

    public record Report(
            boolean valid,
            int rowCount,
            List<String> columns,
            List<Map<String, String>> sample,
            List<CsvReader.Issue> issues
    ) {}

    public record Imported(
            UUID datasetId,
            int version,
            int importedRows,
            String submittedBy,
            Instant submittedAt
    ) {}

    public static class Rejected extends RuntimeException {
        private final Report report;
        private final boolean conflict;

        public Rejected(Report report, boolean conflict) {
            super("No records were imported. Review the reported issues.");
            this.report = report;
            this.conflict = conflict;
        }

        public Report report() {
            return report;
        }

        public boolean conflict() {
            return conflict;
        }
    }

    public Report preview(
            String organisation,
            UUID id,
            int version,
            byte[] bytes
    ) throws SQLException {
        var published = datasets.published(
                organisation,
                id,
                version
        );

        var data = CsvReader.read(bytes, published.definition());

        try (var connection = dataSource.getConnection()) {
            connection.setReadOnly(true);

            return checkExisting(
                    connection,
                    organisation,
                    published,
                    data
            );
        }
    }

    public Imported importCsv(
            String organisation,
            String actor,
            UUID id,
            int version,
            byte[] bytes
    ) throws SQLException {
        var published = datasets.published(
                organisation,
                id,
                version
        );

        var data = CsvReader.read(bytes, published.definition());

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);

            int currentRow = 0;

            try {
                var report = checkExisting(
                        connection,
                        organisation,
                        published,
                        data
                );

                if (!report.valid()) {
                    boolean conflict = report.issues().stream()
                            .anyMatch(issue -> issue.code().equals("EXISTS"));

                    throw new Rejected(report, conflict);
                }

                Instant submittedAt = null;

                try (var insert = connection.prepareStatement(
                        RecordStore.insertSql(published)
                )) {
                    for (var row : data.rows()) {
                        currentRow = row.number();

                        RecordStore.bind(
                                insert,
                                published,
                                organisation,
                                actor,
                                row.values()
                        );

                        try (var result = insert.executeQuery()) {
                            result.next();
                            submittedAt = result.getTimestamp(1).toInstant();
                        }
                    }
                }

                connection.commit();

                return new Imported(
                        id,
                        version,
                        data.rowCount(),
                        actor,
                        submittedAt
                );
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }

                if (failure instanceof SQLException sql
                        && ("23505".equals(sql.getSQLState())
                        || "54000".equals(sql.getSQLState()))) {
                    String message = "23505".equals(sql.getSQLState())
                            ? "This record key now exists. Preview the file again."
                            : "The combined record key is too long. "
                            + "Use shorter identifiers.";

                    var issues = List.of(new CsvReader.Issue(
                            currentRow,
                            "",
                            "CONFLICT",
                            message
                    ));

                    throw new Rejected(report(data, issues), true);
                }

                throw failure;
            }
        }
    }

    private Report checkExisting(
            Connection connection,
            String organisation,
            DatasetRegistry.Published published,
            CsvReader.Data data
    ) throws SQLException {
        var issues = new ArrayList<>(data.issues());

        var keys = published.definition().fields().stream()
                .filter(DatasetSchema.Field::key)
                .toList();

        String sql = "SELECT 1 FROM "
                + RecordStore.table(published.version().tableName())
                + " WHERE \"_organisation_id\" = ?"
                + " AND \"_programme_id\" = ? AND "
                + keys.stream()
                .map(field ->
                        RecordStore.quote(field.id()) + " = ?"
                )
                .collect(Collectors.joining(" AND "));

        try (var query = connection.prepareStatement(sql)) {
            for (var row : data.rows()) {
                query.setString(1, organisation);
                query.setString(2, published.definition().programmeId());

                int index = 3;

                for (var field : keys) {
                    query.setObject(
                            index++,
                            row.values().get(field.id())
                    );
                }

                try (var result = query.executeQuery()) {
                    if (result.next()) {
                        String fields = keys.stream()
                                .map(DatasetSchema.Field::id)
                                .collect(Collectors.joining(", "));

                        CsvReader.issue(issues, new CsvReader.Issue(
                                row.number(),
                                fields,
                                "EXISTS",
                                "A record with this key already exists "
                                        + "in this dataset version."
                        ));
                    }
                }
            }
        }

        return report(data, issues);
    }

    private static Report report(
            CsvReader.Data data,
            List<CsvReader.Issue> issues
    ) {
        return new Report(
                issues.isEmpty(),
                data.rowCount(),
                data.columns(),
                data.sample(),
                List.copyOf(issues)
        );
    }
}