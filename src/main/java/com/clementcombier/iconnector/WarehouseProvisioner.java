package com.clementcombier.iconnector;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;

/** Creates compatible lake tables and checks existing table structures. */
public class WarehouseProvisioner {
    private final DataSource dataSource;
    private final String connectionName;
    private final String allowedSchema;

    public WarehouseProvisioner(
            DataSource dataSource,
            String connectionName,
            String allowedSchema
    ) {
        this.dataSource = dataSource;
        this.connectionName = connectionName;
        this.allowedSchema = allowedSchema;
    }

    public record Ready(
            String datasetId,
            String version,
            String table,
            boolean created
    ) {}

    private record Column(
            String type,
            boolean required,
            Integer precision,
            Integer scale,
            boolean defaultRequired
    ) {}

    /** Creates or verifies the destination table within one transaction. */
    public Ready provision(DatasetDefinition dataset)
            throws SQLException {
        if (!dataset.target().connection().equals(connectionName)
                || !dataset.target().schema().equals(allowedSchema)) {
            throw new IllegalArgumentException(
                    "Provisioning is restricted to connection "
                            + connectionName + " and schema "
                            + allowedSchema + "."
            );
        }

        var plan = new HopPipelineGenerator().generate(dataset);

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);

            try {
                // Serialise table setup across iConnector instances.
                try (var lock = connection.prepareStatement(
                        "SELECT pg_advisory_xact_lock("
                                + "hashtext(?), hashtext(?))"
                )) {
                    lock.setString(1, dataset.target().schema());
                    lock.setString(2, dataset.target().table());
                    lock.execute();
                }

                boolean existed;

                try (var query = connection.prepareStatement("""
                        SELECT
                            c.relkind,
                            obj_description(c.oid, 'pg_class') AS owner_comment
                        FROM pg_class c
                        JOIN pg_namespace n ON n.oid = c.relnamespace
                        WHERE n.nspname = ? AND c.relname = ?
                        """)) {
                    query.setString(1, dataset.target().schema());
                    query.setString(2, dataset.target().table());

                    try (var result = query.executeQuery()) {
                        existed = result.next();

                        if (existed) {
                            boolean table = java.util.Set.of("r", "p")
                                    .contains(result.getString("relkind"));

                            boolean owned = HopPipelineGenerator
                                    .ownerComment(dataset)
                                    .equals(result.getString("owner_comment"));

                            if (!table || !owned) {
                                throw new IllegalStateException(
                                        "Target exists and is not owned "
                                                + "by this iConnector dataset."
                                );
                            }
                        }
                    }
                }

                if (!existed) {
                    try (var statement = connection.createStatement()) {
                        statement.execute(plan.createSql());
                    }
                }

                verify(connection, dataset);
                connection.commit();

                return new Ready(
                        dataset.id(),
                        plan.version(),
                        dataset.target().sqlName(),
                        !existed
                );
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

    /** Checks column types, nullability and primary keys before reuse. */
    private void verify(
            Connection connection,
            DatasetDefinition dataset
    ) throws SQLException {
        var expected = new LinkedHashMap<String, Column>();

        expected.put(
                "_programme_id",
                new Column("text", true, null, null, false)
        );

        expected.put(
                "_member_id",
                new Column("text", true, null, null, false)
        );

        expected.put(
                "_dataset_version",
                new Column("text", true, null, null, false)
        );

        for (var field : dataset.fields()) {
            expected.put(
                    field.name(),
                    new Column(
                            field.postgresType(),
                            field.required(),
                            field.precision(),
                            field.scale(),
                            false
                    )
            );
        }

        expected.put(
                "_ingested_at",
                new Column("timestamptz", true, null, null, true)
        );

        var actual = new HashMap<String, Column>();

        try (var query = connection.prepareStatement("""
                SELECT
                    column_name,
                    udt_name,
                    is_nullable,
                    numeric_precision,
                    numeric_scale,
                    column_default
                FROM information_schema.columns
                WHERE table_schema = ? AND table_name = ?
                """)) {
            query.setString(1, dataset.target().schema());
            query.setString(2, dataset.target().table());

            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    Number precision =
                            (Number) rows.getObject("numeric_precision");

                    Number scale =
                            (Number) rows.getObject("numeric_scale");

                    actual.put(
                            rows.getString("column_name"),
                            new Column(
                                    rows.getString("udt_name"),
                                    rows.getString("is_nullable").equals("NO"),
                                    precision == null
                                            ? null
                                            : precision.intValue(),
                                    scale == null
                                            ? null
                                            : scale.intValue(),
                                    rows.getString("column_default") != null
                            )
                    );
                }
            }
        }

        if (!actual.keySet().equals(expected.keySet())) {
            throw new IllegalStateException(
                    "Target columns differ; "
                            + "an explicit schema migration is required."
            );
        }

        for (Map.Entry<String, Column> entry : expected.entrySet()) {
            Column wanted = entry.getValue();
            Column found = actual.get(entry.getKey());

            boolean decimalMismatch = wanted.precision() != null
                    && (!wanted.precision().equals(found.precision())
                    || !wanted.scale().equals(found.scale()));

            if (!wanted.type().equals(found.type())
                    || wanted.required() != found.required()
                    || decimalMismatch
                    || (wanted.defaultRequired()
                    && !found.defaultRequired())) {
                throw new IllegalStateException(
                        "Target field differs: " + entry.getKey()
                                + "; an explicit schema migration is required."
                );
            }
        }

        var keys = new HashSet<String>();

        try (var rows = connection.getMetaData().getPrimaryKeys(
                null,
                dataset.target().schema(),
                dataset.target().table()
        )) {
            while (rows.next()) {
                keys.add(rows.getString("COLUMN_NAME"));
            }
        }

        if (!keys.equals(new HashSet<>(dataset.keyColumns()))) {
            throw new IllegalStateException(
                    "Target primary key differs; "
                            + "an explicit schema migration is required."
            );
        }
    }
}