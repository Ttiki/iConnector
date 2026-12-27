package com.clementcombier.iconnector.collection;

import java.io.IOException;
import java.security.Principal;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

/** Accepts CSV uploads for an authenticated organisation and published form. */
@RestController
@Profile("postgres")
@RequestMapping(
        "/api/collection/datasets/{id}/versions/{version}/csv"
)
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class CsvImportController {
    private final CsvImportService imports;
    private final OrganisationRegistry organisations;

    public CsvImportController(
            CsvImportService imports,
            OrganisationRegistry organisations
    ) {
        this.imports = imports;
        this.organisations = organisations;
    }

    @PostMapping(
            value = "/preview",
            consumes = "multipart/form-data"
    )
    public CsvImportService.Report preview(
            Principal principal,
            @PathVariable("id") UUID id,
            @PathVariable("version") int version,
            @RequestParam("file") MultipartFile file
    ) throws SQLException, IOException {
        var account = organisations.account(principal.getName());

        return imports.preview(
                account.organisationId(),
                id,
                version,
                read(file)
        );
    }

    @PostMapping(
            value = "/import",
            consumes = "multipart/form-data"
    )
    public ResponseEntity<CsvImportService.Imported> importCsv(
            Principal principal,
            @PathVariable("id") UUID id,
            @PathVariable("version") int version,
            @RequestParam("file") MultipartFile file
    ) throws SQLException, IOException {
        var account = organisations.account(principal.getName());

        var result = imports.importCsv(
                account.organisationId(),
                account.username(),
                id,
                version,
                read(file)
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    private static byte[] read(
            MultipartFile file
    ) throws IOException {
        if (file.getSize() > CsvReader.MAX_BYTES) {
            throw new MaxUploadSizeExceededException(CsvReader.MAX_BYTES);
        }

        try (var stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(CsvReader.MAX_BYTES + 1);

            if (bytes.length > CsvReader.MAX_BYTES) {
                throw new MaxUploadSizeExceededException(CsvReader.MAX_BYTES);
            }

            return bytes;
        }
    }

    @ExceptionHandler(CsvImportService.Rejected.class)
    ResponseEntity<Map<String, Object>> rejected(
            CsvImportService.Rejected failure
    ) {
        return ResponseEntity.status(
                failure.conflict() ? 409 : 422
        ).body(Map.of(
                "detail", failure.getMessage(),
                "report", failure.report()
        ));
    }

    @ExceptionHandler(DatasetRegistry.NotFound.class)
    ResponseEntity<ProblemDetail> missing(
            DatasetRegistry.NotFound failure
    ) {
        return ResponseEntity.status(404).body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.NOT_FOUND,
                        failure.getMessage()
                )
        );
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ProblemDetail> tooLarge(
            MaxUploadSizeExceededException failure
    ) {
        return ResponseEntity.status(413).body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.PAYLOAD_TOO_LARGE,
                        "Choose a CSV file no larger than 4 MiB."
                )
        );
    }
}