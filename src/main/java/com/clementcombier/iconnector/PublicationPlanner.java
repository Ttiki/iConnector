package com.clementcombier.iconnector;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** Describes publication targets without accessing external services. */
public class PublicationPlanner {

    private final PathwayXmlReader reader;

    public PublicationPlanner(PathwayXmlReader reader) {
        this.reader = reader;
    }

    public record Page(
            String elementId,
            String title,
            String label,
            String kind
    ) {}

    public record Preview(
            String programmeId,
            String programmeName,
            String modelVersion,
            List<Page> pages,
            List<String> registryTables,
            List<String> datasetTables,
            List<String> warnings
    ) {
        public Preview {
            pages = List.copyOf(pages);
            registryTables = List.copyOf(registryTables);
            datasetTables = List.copyOf(datasetTables);
            warnings = List.copyOf(warnings);
        }
    }

    /** Produces stable publication targets from a validated document. */
    public Preview preview(
            String programmeId,
            String programmeName,
            byte[] xml
    ) {
        if (programmeId == null
                || !programmeId.matches(
                "[A-Za-z_][A-Za-z0-9_-]{0,63}"
        )) {
            throw new IllegalArgumentException(
                    "programmeId must be a stable identifier "
                            + "of 1–64 characters."
            );
        }

        if (programmeName == null
                || programmeName.isBlank()
                || programmeName.length() > 160
                || programmeName.codePoints()
                .anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "name must contain 1–160 characters "
                            + "without control characters."
            );
        }

        var model = reader.read(xml);

        String rootTitle = "iObservatory/" + programmeId;

        var pages = new ArrayList<Page>();

        pages.add(new Page(
                programmeId,
                rootTitle,
                programmeName,
                "programme"
        ));

        for (var item : model.declarations()) {
            if (Set.of(
                    "activity",
                    "output",
                    "outcome",
                    "impact",
                    "indicator",
                    "datasource"
            ).contains(item.kind())) {

                pages.add(new Page(
                        item.id(),
                        rootTitle + "/" + item.kind() + "/" + item.id(),
                        item.label(),
                        item.kind()
                ));
            }
        }

        return new Preview(
                programmeId,
                programmeName,
                version(xml),
                pages,
                List.of(
                        "iconnector.programmes",
                        "iconnector.model_versions",
                        "iconnector.publication_jobs"
                ),
                List.of(),
                List.of(
                        "Preview only: existing database objects and "
                                + "wiki pages have not been checked.",
                        "Dataset tables and forms require typed dataset "
                                + "definitions; datasource metadata "
                                + "alone is insufficient."
                )
        );
    }

    private static String version(byte[] xml) {
        try {
            byte[] digest = MessageDigest
                    .getInstance("SHA-256")
                    .digest(xml);

            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable.",
                    failure
            );
        }
    }
}