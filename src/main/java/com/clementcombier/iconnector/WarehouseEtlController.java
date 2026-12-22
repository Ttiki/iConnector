package com.clementcombier.iconnector;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Provisions dataset tables in the configured iObservatory warehouse. */
@RestController
@Profile("postgres")
public class WarehouseEtlController {
    private final WarehouseProvisioner provisioner;

    public WarehouseEtlController(
            DataSource source,
            @Value("${iconnector.hop.warehouse-connection:IOBSERVATORY_WAREHOUSE}")
            String connection,
            @Value("${iconnector.hop.target-schema:lake}")
            String schema
    ) {
        provisioner = new WarehouseProvisioner(
                source,
                connection,
                schema
        );
    }

    @PostMapping("/api/etl/provision")
    public WarehouseProvisioner.Ready provision(
            @RequestBody DatasetDefinition definition
    ) throws SQLException {
        return provisioner.provision(definition);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> invalid(
            IllegalArgumentException error
    ) {
        return ResponseEntity.badRequest().body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.BAD_REQUEST,
                        error.getMessage()
                )
        );
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ProblemDetail> conflict(
            IllegalStateException error
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.CONFLICT,
                        error.getMessage()
                )
        );
    }
}