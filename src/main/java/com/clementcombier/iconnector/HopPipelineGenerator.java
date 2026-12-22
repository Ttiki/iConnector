package com.clementcombier.iconnector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

import static com.clementcombier.iconnector.DatasetDefinition.*;

/** Compiles dataset definitions into PostgreSQL DDL and native Hop pipelines. */
public class HopPipelineGenerator {
    public static final String HOP_VERSION = "2.20.0";
    public static final String GENERATOR_VERSION = "postgres-upsert-1";

    public record Plan(
            String datasetId,
            String version,
            String hopVersion,
            List<String> requiredConnections,
            String datasetXml,
            String createSql,
            String selectSql,
            String upsertSql,
            String pipelineXml
    ) {
        public Plan {
            requiredConnections = List.copyOf(requiredConnections);
        }
    }

    /** Builds versioned artifacts without opening database connections. */
    public Plan generate(DatasetDefinition dataset) {
        if (dataset == null) {
            throw new IllegalArgumentException(
                    "A dataset definition is required."
            );
        }

        String definition = definitionXml(dataset);
        String version = digest(definition);

        var connections = new LinkedHashSet<String>();
        connections.add(dataset.source().connection());
        connections.add(dataset.target().connection());

        String select = selectSql(dataset, version);
        String upsert = upsertSql(dataset);

        return new Plan(
                dataset.id(),
                version,
                HOP_VERSION,
                List.copyOf(connections),
                definition,
                createSql(dataset),
                select,
                upsert,
                pipelineXml(dataset, version, select, upsert)
        );
    }

    /** Serializes the execution contract in a stable order for versioning. */
    private String definitionXml(DatasetDefinition d) {
        var xml = new StringBuilder("<dataset version=\"1\">");

        xml.append(tag("generatorVersion", GENERATOR_VERSION))
                .append(tag("hopVersion", HOP_VERSION))
                .append(tag("id", d.id()))
                .append(tag("programmeId", d.programmeId()))
                .append(tag("memberId", d.memberId()));

        for (var entry : List.of(
                java.util.Map.entry("source", d.source()),
                java.util.Map.entry("target", d.target())
        )) {
            Location location = entry.getValue();

            xml.append("<").append(entry.getKey()).append(">")
                    .append(tag("connection", location.connection()))
                    .append(tag("schema", location.schema()))
                    .append(tag("table", location.table()))
                    .append("</").append(entry.getKey()).append(">");
        }

        xml.append("<fields>");

        for (Field field : d.fields()) {
            xml.append("<field>")
                    .append(tag("source", field.source()))
                    .append(tag("name", field.name()))
                    .append(tag("type", field.type().name()))
                    .append(tag(
                            "required",
                            Boolean.toString(field.required())
                    ))
                    .append(tag("key", Boolean.toString(field.key())));

            if (field.precision() != null) {
                xml.append(tag(
                                "precision",
                                field.precision().toString()
                        ))
                        .append(tag("scale", field.scale().toString()));
            }

            xml.append("</field>");
        }

        xml.append("</fields><filters>");

        for (Filter filter : d.filters()) {
            xml.append("<filter>")
                    .append(tag("column", filter.column()))
                    .append(tag("value", filter.value()))
                    .append("</filter>");
        }

        return xml.append("</filters></dataset>").toString();
    }

    private String createSql(DatasetDefinition d) {
        var columns = new ArrayList<String>(List.of(
                "  \"_programme_id\" text NOT NULL",
                "  \"_member_id\" text NOT NULL",
                "  \"_dataset_version\" text NOT NULL"
        ));

        for (Field field : d.fields()) {
            columns.add(
                    "  " + quote(field.name()) + " " + field.sqlType()
                            + (field.required() ? " NOT NULL" : "")
            );
        }

        columns.add(
                "  \"_ingested_at\" timestamptz NOT NULL "
                        + "DEFAULT clock_timestamp()"
        );

        columns.add(
                "  PRIMARY KEY (" + quoted(d.keyColumns()) + ")"
        );

        return "CREATE SCHEMA IF NOT EXISTS "
                + quote(d.target().schema()) + ";\n"
                + "CREATE TABLE " + d.target().sqlName() + " (\n"
                + String.join(",\n", columns) + "\n);\n"
                + "COMMENT ON TABLE " + d.target().sqlName()
                + " IS " + literal(ownerComment(d)) + ";\n";
    }

    public static String ownerComment(DatasetDefinition d) {
        return "iConnector dataset:" + d.id();
    }

    private String selectSql(DatasetDefinition d, String version) {
        var values = new ArrayList<String>(List.of(
                "CAST(" + literal(d.programmeId())
                        + " AS text) AS \"_programme_id\"",

                "CAST(" + literal(d.memberId())
                        + " AS text) AS \"_member_id\"",

                "CAST(" + literal(version)
                        + " AS text) AS \"_dataset_version\""
        ));

        for (Field field : d.fields()) {
            values.add(
                    "CAST(" + quote(field.source())
                            + " AS " + field.sourceCastType() + ") AS "
                            + quote(field.name())
            );
        }

        String filter = d.filters().isEmpty()
                ? ""
                : "\nWHERE " + d.filters().stream()
                .map(item ->
                        quote(item.column())
                                + " = " + literal(item.value())
                )
                .collect(Collectors.joining(" AND "));

        return "SELECT\n  " + String.join(",\n  ", values)
                + "\nFROM " + d.source().sqlName()
                + filter;
    }

    private List<String> parameterFields(DatasetDefinition d) {
        var fields = new ArrayList<String>(List.of(
                "_programme_id",
                "_member_id",
                "_dataset_version"
        ));

        d.fields().stream().map(Field::name).forEach(fields::add);

        return fields;
    }

    private String upsertSql(DatasetDefinition d) {
        List<String> fields = parameterFields(d);

        var updates = new ArrayList<String>();
        updates.add(
                "\"_dataset_version\" = EXCLUDED.\"_dataset_version\""
        );

        for (Field field : d.fields()) {
            if (!field.key()) {
                updates.add(
                        quote(field.name())
                                + " = EXCLUDED." + quote(field.name())
                );
            }
        }

        updates.add("\"_ingested_at\" = clock_timestamp()");

        return "INSERT INTO " + d.target().sqlName()
                + " (" + quoted(fields) + ")\n"
                + "VALUES ("
                + String.join(
                ", ",
                java.util.Collections.nCopies(fields.size(), "?")
        )
                + ")\nON CONFLICT (" + quoted(d.keyColumns())
                + ") DO UPDATE SET\n  "
                + String.join(",\n  ", updates);
    }

    private String pipelineXml(
            DatasetDefinition d,
            String version,
            String select,
            String upsert
    ) {
        var xml = new StringBuilder(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<pipeline>\n<info>"
        );

        xml.append(tag(
                        "name",
                        "iconnector_" + d.id() + "_"
                                + version.substring(0, 12)
                ))
                .append(tag(
                        "description",
                        "Generated PostgreSQL read/upsert for "
                                + d.programmeId() + "/" + d.memberId()
                ))
                .append(tag("pipeline_version", "1"))
                .append("</info>\n")
                .append("<order><hop>")
                .append(tag("from", "Read source"))
                .append(tag("to", "Upsert lake"))
                .append(tag("enabled", "Y"))
                .append("</hop></order>\n");

        xml.append(transformStart("Read source", "TableInput", 120))
                .append(tag("connection", d.source().connection()))
                .append(tag("sql", select))
                .append(tag("limit", "0"))
                .append(tag("execute_each_row", "N"))
                .append(tag("variables_active", "N"))
                .append(tag("sql_from_file", ""))
                .append("</transform>\n");

        xml.append(transformStart("Upsert lake", "ExecSql", 420))
                .append(tag("connection", d.target().connection()))
                .append(tag("sql", upsert))
                .append(tag("execute_each_row", "Y"))
                .append(tag("single_statement", "Y"))
                .append(tag("replace_variables", "N"))
                .append(tag("set_params", "Y"))
                .append(tag("sql_from_file", ""))
                .append("<arguments>");

        for (String field : parameterFields(d)) {
            xml.append("<argument>")
                    .append(tag("name", field))
                    .append("</argument>");
        }

        return xml.append(
                "</arguments></transform>\n</pipeline>\n"
        ).toString();
    }

    private static String transformStart(
            String name,
            String type,
            int x
    ) {
        return "<transform>"
                + tag("name", name)
                + tag("type", type)
                + tag("copies", "1")
                + tag("distribute", "N")
                + "<GUI>"
                + tag("xloc", Integer.toString(x))
                + tag("yloc", "160")
                + "</GUI>";
    }

    private static String quoted(List<String> names) {
        return names.stream()
                .map(DatasetDefinition::quote)
                .collect(Collectors.joining(", "));
    }

    private static String tag(String name, String value) {
        String escaped = value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");

        return "<" + name + ">" + escaped + "</" + name + ">";
    }

    private static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}