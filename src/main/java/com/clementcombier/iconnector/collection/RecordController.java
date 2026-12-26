package com.clementcombier.iconnector.collection;

import java.security.Principal;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

/** Accepts records using the authenticated account's organisation and username. */
@RestController
@Profile("postgres")
@RequestMapping(
        "/api/collection/datasets/{id}/versions/{version}/records"
)
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class RecordController {
    private final RecordStore records;
    private final OrganisationRegistry organisations;

    public RecordController(
            RecordStore records,
            OrganisationRegistry organisations
    ) {
        this.records = records;
        this.organisations = organisations;
    }

    public record Submission(Map<String, Object> values) {}

    @PostMapping
    public ResponseEntity<RecordStore.Saved> save(
            Principal principal,
            @PathVariable("id") UUID id,
            @PathVariable("version") int version,
            @RequestBody Submission submission
    ) throws SQLException {
        var account = organisations.account(principal.getName());

        var saved = records.save(
                account.organisationId(),
                account.username(),
                id,
                version,
                submission.values()
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @ExceptionHandler(RecordStore.InvalidRecord.class)
    ResponseEntity<Map<String, Object>> invalid(
            RecordStore.InvalidRecord failure
    ) {
        return ResponseEntity.status(422).body(Map.of(
                "detail", failure.getMessage(),
                "issues", failure.issues()
        ));
    }

    @ExceptionHandler(RecordStore.DuplicateRecord.class)
    ResponseEntity<ProblemDetail> duplicate(
            RecordStore.DuplicateRecord failure
    ) {
        return problem(HttpStatus.CONFLICT, failure.getMessage());
    }

    @ExceptionHandler(DatasetRegistry.NotFound.class)
    ResponseEntity<ProblemDetail> missing(
            DatasetRegistry.NotFound failure
    ) {
        return problem(HttpStatus.NOT_FOUND, failure.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> malformed(
            HttpMessageNotReadableException failure
    ) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid record JSON.");
    }

    private ResponseEntity<ProblemDetail> problem(
            HttpStatus status,
            String message
    ) {
        return ResponseEntity.status(status)
                .body(ProblemDetail.forStatusAndDetail(status, message));
    }
}