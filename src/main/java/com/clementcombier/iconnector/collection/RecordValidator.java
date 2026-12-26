package com.clementcombier.iconnector.collection;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Validates values against a published form for manual entry and future imports. */
public final class RecordValidator {
    private RecordValidator() {}

    public record Issue(String field, String message) {}

    public record Result(
            Map<String, Object> values,
            List<Issue> issues
    ) {
        public Result {
            values = Collections.unmodifiableMap(
                    new LinkedHashMap<>(values)
            );

            issues = List.copyOf(issues);
        }

        public boolean valid() {
            return issues.isEmpty();
        }
    }

    public static Result validate(
            DatasetSchema schema,
            Map<String, ?> submitted
    ) {
        var values = new LinkedHashMap<String, Object>();
        var issues = new ArrayList<Issue>();

        if (submitted == null || submitted.size() > 64) {
            return new Result(
                    values,
                    List.of(new Issue(
                            "",
                            "Provide a record containing at most 64 fields."
                    ))
            );
        }

        Set<String> allowed = schema.fields().stream()
                .map(DatasetSchema.Field::id)
                .collect(Collectors.toSet());

        for (String id : submitted.keySet()) {
            if (!allowed.contains(id)) {
                issues.add(new Issue(
                        id,
                        "This field is not in the published form."
                ));
            }
        }

        for (var field : schema.fields()) {
            Object raw = submitted.get(field.id());

            if (raw != null && !(raw instanceof String)) {
                issues.add(new Issue(
                        field.id(),
                        "Send this value as text."
                ));
                continue;
            }

            String text = (String) raw;

            if (text == null || text.isBlank()) {
                if (field.required()) {
                    issues.add(new Issue(
                            field.id(),
                            "This field is required."
                    ));
                }

                values.put(field.id(), null);
                continue;
            }

            if (text.length() > 10_000 || text.indexOf('\0') >= 0) {
                issues.add(new Issue(
                        field.id(),
                        "Use at most 10,000 characters, without null characters."
                ));
                continue;
            }

            try {
                values.put(field.id(), parse(field, text));
            } catch (
                    IllegalArgumentException
                    | ArithmeticException
                    | DateTimeException invalid
            ) {
                String message = switch (field.type()) {
                    case STRING -> "Enter a valid text value.";

                    case INTEGER ->
                            "Enter a whole number between "
                                    + "-9223372036854775808 and "
                                    + "9223372036854775807.";

                    case DECIMAL ->
                            "Enter a decimal with at most "
                                    + (field.precision() - field.scale())
                                    + " integer digits and "
                                    + field.scale()
                                    + " decimal places.";

                    case DATE ->
                            "Enter a valid date as YYYY-MM-DD, "
                                    + "with a year from 0001 to 9999.";

                    case BOOLEAN -> "Choose true or false.";
                };

                issues.add(new Issue(field.id(), message));
            }
        }

        return new Result(values, issues);
    }

    private static Object parse(
            DatasetSchema.Field field,
            String original
    ) {
        String text = original.strip();

        return switch (field.type()) {
            case STRING -> original;

            case INTEGER -> {
                if (!text.matches("[+-]?[0-9]+")) {
                    throw new IllegalArgumentException();
                }

                yield Long.valueOf(text);
            }

            case DECIMAL -> {
                if (!text.matches(
                        "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)"
                )) {
                    throw new IllegalArgumentException();
                }

                // Exact conversion prevents silent rounding of measurements.
                BigDecimal value = new BigDecimal(text)
                        .setScale(
                                field.scale(),
                                RoundingMode.UNNECESSARY
                        );

                if (value.precision() > field.precision()) {
                    throw new IllegalArgumentException();
                }

                yield value;
            }

            case DATE -> {
                if (!text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                    throw new IllegalArgumentException();
                }

                LocalDate value = LocalDate.parse(text);

                if (value.getYear() < 1) {
                    throw new IllegalArgumentException();
                }

                yield value;
            }

            case BOOLEAN -> {
                if (!text.equalsIgnoreCase("true")
                        && !text.equalsIgnoreCase("false")) {
                    throw new IllegalArgumentException();
                }

                yield Boolean.valueOf(text);
            }
        };
    }
}