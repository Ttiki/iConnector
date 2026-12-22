package com.clementcombier.iconnector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

/** Publishes immutable generated files inside a configured Hop project. */
public class HopProjectWriter {
    private final Path project;

    public HopProjectWriter(String directory) {
        project = directory == null || directory.isBlank()
                ? null
                : Path.of(directory).toAbsolutePath().normalize();
    }

    public record Published(
            boolean created,
            String version,
            String pipelineFile,
            String createSqlFile,
            String definitionFile,
            List<String> requiredConnections
    ) {}

    /** Publishes a new version while preserving existing project settings. */
    public synchronized Published publish(
            DatasetDefinition dataset,
            HopPipelineGenerator.Plan plan
    ) throws IOException {
        if (project == null) {
            throw new UnsupportedOperationException(
                    "Configure ICONNECTOR_HOP_PROJECT_DIRECTORY "
                            + "before generating project files."
            );
        }

        Files.createDirectories(project.resolve("metadata"));

        Path config = project.resolve("project-config.json");

        try {
            Files.writeString(
                    config,
                    """
                    {"metadataBaseFolder":"${PROJECT_HOME}/metadata","parentProjectName":"default"}
                    """,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW
            );
        } catch (java.nio.file.FileAlreadyExistsException existing) {
            // Existing project settings belong to its operator.
        }

        Path parent = project.resolve("pipelines/iconnector")
                .resolve(dataset.programmeId())
                .resolve(dataset.memberId())
                .resolve(dataset.id());

        Files.createDirectories(parent);

        Path directory = parent.resolve(plan.version());

        var files = Map.of(
                "pipeline.hpl", plan.pipelineXml(),
                "create.sql", plan.createSql(),
                "dataset.xml", plan.datasetXml()
        );

        if (Files.exists(directory)) {
            verify(directory, files);
            return published(false, directory, plan);
        }

        Path temporary = Files.createTempDirectory(
                parent,
                ".generating-"
        );

        try {
            for (var entry : files.entrySet()) {
                Files.writeString(
                        temporary.resolve(entry.getKey()),
                        entry.getValue(),
                        StandardCharsets.UTF_8
                );
            }

            try {
                try {
                    Files.move(
                            temporary,
                            directory,
                            StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, directory);
                }
            } catch (IOException conflict) {
                if (!Files.isDirectory(directory)) {
                    throw conflict;
                }

                verify(directory, files);
                return published(false, directory, plan);
            }

            return published(true, directory, plan);
        } finally {
            if (Files.exists(temporary)) {
                for (String file : files.keySet()) {
                    Files.deleteIfExists(temporary.resolve(file));
                }

                Files.delete(temporary);
            }
        }
    }

    private static void verify(
            Path directory,
            Map<String, String> files
    ) throws IOException {
        for (var entry : files.entrySet()) {
            Path file = directory.resolve(entry.getKey());

            if (!Files.isRegularFile(file)
                    || !Files.readString(file).equals(entry.getValue())) {
                throw new IllegalStateException(
                        "Generated version has been modified: "
                                + directory
                );
            }
        }
    }

    private static Published published(
            boolean created,
            Path directory,
            HopPipelineGenerator.Plan plan
    ) {
        return new Published(
                created,
                plan.version(),
                directory.resolve("pipeline.hpl").toString(),
                directory.resolve("create.sql").toString(),
                directory.resolve("dataset.xml").toString(),
                plan.requiredConnections()
        );
    }
}