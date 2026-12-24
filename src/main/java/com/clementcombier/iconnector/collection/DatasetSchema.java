package com.clementcombier.iconnector.collection;

import java.util.HashSet;
import java.util.List;

/** Defines the fields shared by a collection form, file template and data table. */
public record DatasetSchema(
        String programmeId,
        String name,
        List<Field> fields
) {
    public enum Type {
        STRING,
        INTEGER,
        DECIMAL,
        DATE,
        BOOLEAN
    }

    public record Field(
            String id,
            String label,
            Type type,
            boolean required,
            boolean key,
            Integer precision,
            Integer scale
    ) {
        public Field {
            if (id == null || !id.matches("[a-z][a-z0-9_]{0,62}")) {
                throw new IllegalArgumentException(
                        "Field IDs must start with a lowercase letter and "
                                + "contain only letters, digits and underscores."
                );
            }

            label = text(label, "Field label", 120);

            if (type == null) {
                throw new IllegalArgumentException("Choose a field type.");
            }

            if (key && !required) {
                throw new IllegalArgumentException(
                        "Record-key fields must be required: " + id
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
                            "Decimal fields need precision 1–38 "
                                    + "and scale 0–precision."
                    );
                }
            } else if (precision != null || scale != null) {
                throw new IllegalArgumentException(
                        "Only decimal fields accept precision and scale."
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
    }

    public DatasetSchema {
        identifier(programmeId, "Programme ID");
        name = text(name, "Dataset name", 120);

        if (fields == null || fields.isEmpty() || fields.size() > 64) {
            throw new IllegalArgumentException(
                    "Define between 1 and 64 fields."
            );
        }

        var ids = new HashSet<String>();

        for (Field field : fields) {
            if (field == null || !ids.add(field.id())) {
                throw new IllegalArgumentException(
                        "Field IDs must be nonempty and unique."
                );
            }
        }

        long keys = fields.stream()
                .filter(Field::key)
                .count();

        // Organisation and programme occupy two positions in the PostgreSQL key.
        if (keys < 1 || keys > 30) {
            throw new IllegalArgumentException(
                    "Select between 1 and 30 record-key fields."
            );
        }

        fields = List.copyOf(fields);
    }

    public static void identifier(String value, String label) {
        if (value == null
                || !value.matches("[A-Za-z_][A-Za-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException(
                    label + " must be an identifier of 1–64 characters."
            );
        }
    }

    private static String text(String value, String label, int limit) {
        if (value == null
                || value.isBlank()
                || value.length() > limit
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    label + " must contain 1–" + limit + " printable characters."
            );
        }

        return value.strip();
    }
}