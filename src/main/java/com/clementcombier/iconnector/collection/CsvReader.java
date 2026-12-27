package com.clementcombier.iconnector.collection;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.csv.CSVFormat;

/** Reads bounded UTF-8 CSV files and reuses the manual-entry validation rules. */
public final class CsvReader {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final int MAX_ROWS = 1000;

    private CsvReader() {}

    public record Issue(
            int row,
            String field,
            String code,
            String message
    ) {}

    public record Row(
            int number,
            Map<String, Object> values
    ) {}

    public record Data(
            int rowCount,
            List<String> columns,
            List<Row> rows,
            List<Map<String, String>> sample,
            List<Issue> issues
    ) {
        public Data {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
            sample = List.copyOf(sample);
            issues = List.copyOf(issues);
        }
    }

    static void issue(List<Issue> issues, Issue issue) {
        if (issues.size() < 200) {
            issues.add(issue);
        }
    }

    public static Data read(
            byte[] bytes,
            DatasetSchema definition
    ) {
        var columns = definition.fields().stream()
                .map(DatasetSchema.Field::id)
                .toList();

        var rows = new ArrayList<Row>();
        var sample = new ArrayList<Map<String, String>>();
        var issues = new ArrayList<Issue>();

        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            return new Data(
                    0, columns, rows, sample,
                    List.of(new Issue(
                            0,
                            "",
                            "FILE",
                            "Choose a nonempty CSV file no larger than 4 MiB."
                    ))
            );
        }

        String text;

        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalid) {
            return new Data(
                    0, columns, rows, sample,
                    List.of(new Issue(
                            0,
                            "",
                            "ENCODING",
                            "Save the file as UTF-8 CSV."
                    ))
            );
        }

        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }

        int count = 0;

        try (var parser = CSVFormat.RFC4180.builder()
                .setIgnoreEmptyLines(true)
                .get()
                .parse(new StringReader(text))) {
            var records = parser.iterator();

            if (!records.hasNext()) {
                return new Data(
                        0, columns, rows, sample,
                        List.of(new Issue(
                                1,
                                "",
                                "HEADER",
                                "The CSV header is missing."
                        ))
                );
            }

            var header = records.next().toList();
            var seen = new HashSet<String>();

            for (String id : header) {
                if (!seen.add(id)) {
                    issue(issues, new Issue(
                            1,
                            id,
                            "HEADER",
                            "This column occurs more than once."
                    ));
                }

                if (!columns.contains(id)) {
                    issue(issues, new Issue(
                            1,
                            id,
                            "HEADER",
                            "This column is not in the published form."
                    ));
                }
            }

            for (String id : columns) {
                if (!seen.contains(id)) {
                    issue(issues, new Issue(
                            1,
                            id,
                            "HEADER",
                            "This column is missing."
                    ));
                }
            }

            if (!issues.isEmpty()) {
                return new Data(0, columns, rows, sample, issues);
            }

            var keys = definition.fields().stream()
                    .filter(DatasetSchema.Field::key)
                    .map(DatasetSchema.Field::id)
                    .toList();

            var firstRows = new HashMap<List<Object>, Integer>();

            while (records.hasNext()) {
                var record = records.next();
                int number = Math.toIntExact(record.getRecordNumber());

                if (++count > MAX_ROWS) {
                    issue(issues, new Issue(
                            number,
                            "",
                            "LIMIT",
                            "Import at most 1,000 data rows at a time."
                    ));
                    break;
                }

                if (record.size() != header.size()) {
                    issue(issues, new Issue(
                            number,
                            "",
                            "COLUMNS",
                            "Expected " + header.size()
                                    + " cells, found " + record.size() + "."
                    ));
                    continue;
                }

                var raw = new LinkedHashMap<String, String>();

                for (int i = 0; i < header.size(); i++) {
                    raw.put(header.get(i), record.get(i));
                }

                if (sample.size() < 5) {
                    var displayed = new LinkedHashMap<String, String>();

                    for (String id : columns) {
                        String value = raw.get(id);

                        displayed.put(
                                id,
                                value.length() > 200
                                        ? value.substring(0, 200) + "…"
                                        : value
                        );
                    }

                    sample.add(displayed);
                }

                var checked = RecordValidator.validate(definition, raw);

                for (var problem : checked.issues()) {
                    issue(issues, new Issue(
                            number,
                            problem.field(),
                            "VALUE",
                            problem.message()
                    ));
                }

                if (!checked.valid()) {
                    continue;
                }

                var key = keys.stream()
                        .map(checked.values()::get)
                        .toList();

                Integer previous = firstRows.putIfAbsent(key, number);

                if (previous != null) {
                    issue(issues, new Issue(
                            number,
                            String.join(", ", keys),
                            "DUPLICATE",
                            "The record key duplicates row " + previous + "."
                    ));
                }

                rows.add(new Row(number, checked.values()));
            }

            if (count == 0) {
                issue(issues, new Issue(
                        0,
                        "",
                        "EMPTY",
                        "The file contains no data rows."
                ));
            }
        } catch (
                IOException
                | UncheckedIOException
                | IllegalArgumentException invalid
        ) {
            issue(issues, new Issue(
                    0,
                    "",
                    "CSV",
                    "Malformed CSV. Check quoted values, commas "
                            + "and escaped quotation marks."
            ));
        }

        return new Data(count, columns, rows, sample, issues);
    }
}