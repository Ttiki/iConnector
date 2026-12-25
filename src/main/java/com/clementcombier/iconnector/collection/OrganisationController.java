package com.clementcombier.iconnector.collection;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

/** Exposes first installation and the organisation/account dashboard. */
@RestController
@Profile("postgres")
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class OrganisationController {
    private final OrganisationRegistry organisations;

    public OrganisationController(OrganisationRegistry organisations) {
        this.organisations = organisations;
    }

    public record Installation(
            String organisationId,
            String organisationName,
            String username,
            String password
    ) {
        @Override
        public String toString() {
            return "Installation[username=" + username + "]";
        }
    }

    public record NewOrganisation(String name) {}

    public record NewAccount(
            String username,
            String password,
            String organisationId,
            boolean administrator
    ) {
        @Override
        public String toString() {
            return "NewAccount[username=" + username + "]";
        }
    }

    @GetMapping("/api/installation")
    public Map<String, Object> installation(
            CsrfToken csrf
    ) throws SQLException {
        return Map.of(
                "configured", organisations.configured(),
                "csrfHeader", csrf.getHeaderName(),
                "csrfToken", csrf.getToken()
        );
    }

    @PostMapping("/api/installation/setup")
    public Map<String, Boolean> install(
            @RequestBody Installation request
    ) throws SQLException {
        organisations.install(
                request.organisationId(),
                request.organisationName(),
                request.username(),
                request.password()
        );

        return Map.of("configured", true);
    }

    @GetMapping("/api/admin/organisations")
    public List<OrganisationRegistry.Organisation> organisations()
            throws SQLException {
        return organisations.organisations();
    }

    @PostMapping("/api/admin/organisations")
    public OrganisationRegistry.Organisation createOrganisation(
            @RequestBody NewOrganisation request
    ) throws SQLException {
        return organisations.createOrganisation(request.name());
    }

    @GetMapping("/api/admin/accounts")
    public List<OrganisationRegistry.Account> accounts()
            throws SQLException {
        return organisations.accounts();
    }

    @PostMapping("/api/admin/accounts")
    public OrganisationRegistry.Account createAccount(
            @RequestBody NewAccount request
    ) throws SQLException {
        return organisations.createAccount(
                request.username(),
                request.password(),
                request.organisationId(),
                request.administrator()
        );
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
        return problem(HttpStatus.BAD_REQUEST, "Invalid request JSON.");
    }

    private ResponseEntity<ProblemDetail> problem(
            HttpStatus status,
            String message
    ) {
        return ResponseEntity.status(status)
                .body(ProblemDetail.forStatusAndDetail(status, message));
    }
}