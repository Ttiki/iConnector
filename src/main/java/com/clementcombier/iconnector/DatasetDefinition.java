package com.clementcombier.iconnector;

import java.util.HashSet;
import java.util.List;

/** Defines a PostgreSQL dataset, its organisation context and field mappings. */
public record DatasetDefinition(
        String id,
        String programmeId,
        String memberId,
        Location source,
        Location target,
        List<Field> fields,
        List<Filter> filters
) {
    public enum Type {
        STRING,
        INTEGER,
        DECIMAL,
        DATE,
        BOOLEAN
    }

    /** Identifies a table through a named Hop database connection. */
    public record Location(
            String connection,
            String schema,
            String table
    ) {
        public Location {
            token(connection, "connection");
            identifier(schema, "schema");
            identifier(table, "table");
        }

        public String sqlName() {
            return quote(schema) + "." + quote(table);
        }
    }

    /** Restricts source records using an equality comparison. */
    public record Filter(String column, String value) {
        public Filter {
            identifier(column, "filter column");

            if (value == null
                    || value.length() > 500
                    || value.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException(
                        "Filter values must be single-line text "
                                + "of at most 500 characters."
                );
            }
        }
    }

    /** Maps a source column to a typed destination field. */
    public record Field(
            String source,
            String name,
            Type type,
            boolean required,
            boolean key,
            Integer precision,
            Integer scale
    ) {
        public Field {
            identifier(source, "source column");

            if (name == null || !name.matches("[a-z][a-z0-9_]{0,62}")) {
                throw new IllegalArgumentException(
                        "Target field names must use lowercase letters, "
                                + "digits and underscores, starting with a letter."
                );
            }

            if (type == null) {
                throw new IllegalArgumentException(
                        "Every field needs a type."
                );
            }

            if (key && !required) {
                throw new IllegalArgumentException(
                        "Key fields must be required: " + name
                );
            }

            if (type == Type.DECIMAL) {
                if (precision == null
                        || scale == null
                        || precision < 1
                        || precision > 38
                        || scale < 0
                        || scale > precision) {
                    throw new IllegalArgumentException(
                            "DECIMAL needs precision 1–38 "
                                    + "and scale 0–precision."
                    );
                }
            } else if (precision != null || scale != null) {
                throw new IllegalArgumentException(
                        "Only DECIMAL fields accept precision and scale."
                );
            }
        }

        public String sqlType() {
            return switch (type) {
                case STRING -> "text";
                case INTEGER -> "bigint";
                case DECIMAL -> "numeric(" + precision + "," + scale + ")";
                case DATE -> "date";
                case BOOLEAN -> "boolean";
            };
        }

        public String postgresType() {
            return switch (type) {
                case STRING -> "text";
                case INTEGER -> "int8";
                case DECIMAL -> "numeric";
                case DATE -> "date";
                case BOOLEAN -> "bool";
            };
        }

        public String sourceCastType() {
            // Precision 38 makes Hop preserve decimals as BigDecimal.
            return type == Type.DECIMAL
                    ? "numeric(38," + scale + ")"
                    : sqlType();
        }
    }

    public DatasetDefinition {
        token(id, "dataset id");
        token(programmeId, "programme id");
        token(memberId, "member id");

        if (source == null || target == null) {
            throw new IllegalArgumentException(
                    "Source and target are required."
            );
        }

        if (source.equals(target)) {
            throw new IllegalArgumentException(
                    "Source and target must differ."
            );
        }

        if (fields == null || fields.isEmpty() || fields.size() > 64) {
            throw new IllegalArgumentException("Define 1–64 fields.");
        }

        var names = new HashSet<String>();

        for (Field field : fields) {
            if (field == null || !names.add(field.name())) {
                throw new IllegalArgumentException(
                        "Target field names must be unique."
                );
            }
        }

        long keyCount = fields.stream().filter(Field::key).count();

        if (keyCount == 0) {
            throw new IllegalArgumentException(
                    "Declare at least one record key."
            );
        }

        // Programme and member occupy two columns of the composite key.
        if (keyCount > 30) {
            throw new IllegalArgumentException(
                    "Maximum 30 business-key fields."
            );
        }

        fields = List.copyOf(fields);

        if (filters != null
                && filters.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException(
                    "Filters cannot contain null entries."
            );
        }

        filters = filters == null ? List.of() : List.copyOf(filters);

        if (filters.size() > 16) {
            throw new IllegalArgumentException(
                    "Maximum 16 equality filters."
            );
        }

        var filtered = new HashSet<String>();

        for (Filter filter : filters) {
            if (!filtered.add(filter.column())) {
                throw new IllegalArgumentException(
                        "Filter columns must be unique."
                );
            }
        }
    }

    public List<String> keyColumns() {
        var keys = new java.util.ArrayList<String>(
                List.of("_programme_id", "_member_id")
        );

        fields.stream()
                .filter(Field::key)
                .map(Field::name)
                .forEach(keys::add);

        return List.copyOf(keys);
    }

    public static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    public static String literal(String value) {
        return "E'"
                + value.replace("\\", "\\\\").replace("'", "''")
                + "'";
    }

    private static void token(String value, String label) {
        if (value == null
                || !value.matches("[A-Za-z_][A-Za-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException(
                    "Invalid " + label
                            + ": use an identifier of 1–64 characters."
            );
        }
    }

    private static void identifier(String value, String label) {
        if (value == null
                || !value.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) {
            throw new IllegalArgumentException(
                    "Invalid " + label
                            + ": use a PostgreSQL identifier "
                            + "of 1–63 characters."
            );
        }
    }
}