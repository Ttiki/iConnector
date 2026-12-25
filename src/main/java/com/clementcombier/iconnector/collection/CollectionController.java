package com.clementcombier.iconnector.collection;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

/** Exposes the authenticated organisation's dataset designer and registry. */
@RestController
@Profile("postgres")
@RequestMapping("/api/collection")
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class CollectionController {
    private final DatasetRegistry registry;
    private final OrganisationRegistry organisations;

    public CollectionController(
            DatasetRegistry registry,
            OrganisationRegistry organisations
    ) {
        this.registry = registry;
        this.organisations = organisations;
    }

    public record Edit(int revision, DatasetSchema definition) {
        public Edit {
            if (revision < 1 || definition == null) {
                throw new IllegalArgumentException(
                        "A revision and dataset definition are required."
                );
            }
        }
    }

    public record Publish(int revision) {
        public Publish {
            if (revision < 1) {
                throw new IllegalArgumentException(
                        "A draft revision is required."
                );
            }
        }
    }

    @GetMapping("/session")
    public Map<String, Object> session(
            Principal principal,
            CsrfToken csrf
    ) throws SQLException {
        var account = account(principal);

        return Map.of(
                "username", account.username(),
                "organisationId", account.organisationId(),
                "organisationName", account.organisationName(),
                "administrator", account.administrator(),
                "csrfHeader", csrf.getHeaderName(),
                "csrfToken", csrf.getToken()
        );
    }
    @GetMapping("/datasets")
    public List<DatasetRegistry.Summary> list(
            Principal principal
    ) throws SQLException {
        return registry.list(account(principal).organisationId());
    }

    @GetMapping("/datasets/{id}")
    public DatasetRegistry.Detail get(
            Principal principal,
            @PathVariable("id") UUID id
    ) throws SQLException {
        return registry.get(account(principal).organisationId(), id);
    }

    @PostMapping("/datasets")
    public DatasetRegistry.Detail create(
            Principal principal,
            @RequestBody DatasetSchema definition
    ) throws SQLException {
        var account = account(principal);

        return registry.create(
                account.organisationId(),
                account.username(),
                definition
        );
    }

    @PutMapping("/datasets/{id}")
    public DatasetRegistry.Detail save(
            Principal principal,
            @PathVariable("id") UUID id,
            @RequestBody Edit edit
    ) throws SQLException {
        var account = account(principal);

        return registry.save(
                account.organisationId(),
                account.username(),
                id,
                edit.revision(),
                edit.definition()
        );
    }

    @PostMapping("/datasets/{id}/publish")
    public DatasetRegistry.Published publish(
            Principal principal,
            @PathVariable("id") UUID id,
            @RequestBody Publish request
    ) throws SQLException {
        var account = account(principal);

        return registry.publish(
                account.organisationId(),
                account.username(),
                id,
                request.revision()
        );
    }

    @GetMapping("/datasets/{id}/versions/{version}")
    public DatasetRegistry.Published version(
            Principal principal,
            @PathVariable("id") UUID id,
            @PathVariable("version") int version
    ) throws SQLException {
        return registry.published(
                account(principal).organisationId(),
                id,
                version
        );
    }

    @GetMapping("/datasets/{id}/versions/{version}/template.csv")
    public ResponseEntity<byte[]> template(
            Principal principal,
            @PathVariable("id") UUID id,
            @PathVariable("version") int version
    ) throws SQLException {
        var published = registry.published(
                account(principal).organisationId(),
                id,
                version
        );

        String header = String.join(
                ",",
                published.definition().fields().stream()
                        .map(DatasetSchema.Field::id)
                        .toList()
        ) + "\r\n";

        return ResponseEntity.ok()
                .header("Content-Type", "text/csv; charset=utf-8")
                .header(
                        "Content-Disposition",
                        "attachment; filename=dataset-"
                                + id
                                + "-v"
                                + version
                                + ".csv"
                )
                .body(header.getBytes(StandardCharsets.UTF_8));
    }

    private OrganisationRegistry.Account account(
            Principal principal
    ) throws SQLException {
        return organisations.account(principal.getName());
    }

    @ExceptionHandler(DatasetRegistry.NotFound.class)
    ResponseEntity<ProblemDetail> missing(DatasetRegistry.NotFound error) {
        return problem(HttpStatus.NOT_FOUND, error.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> conflict(IllegalStateException error) {
        return problem(HttpStatus.CONFLICT, error.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException error) {
        return problem(HttpStatus.BAD_REQUEST, error.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> unreadable(
            HttpMessageNotReadableException error
    ) {
        Throwable cause = error.getMostSpecificCause();

        String message = cause instanceof IllegalArgumentException
                ? cause.getMessage()
                : "Invalid dataset JSON.";

        return problem(HttpStatus.BAD_REQUEST, message);
    }

    private ResponseEntity<ProblemDetail> problem(
            HttpStatus status,
            String message
    ) {
        return ResponseEntity.status(status)
                .body(ProblemDetail.forStatusAndDetail(status, message));
    }
}