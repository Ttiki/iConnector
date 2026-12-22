package com.clementcombier.iconnector;

import java.io.IOException;
import java.net.URI;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.LoggerFactory;

import org.springframework.context.annotation.Profile;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.web.server.ResponseStatusException;

/** Accepts publication requests and exposes their progress and retained XML. */
@RestController
@Profile("postgres")
@RequestMapping("/api")
public class RegistryController {

    private final PublicationStore store;

    public RegistryController(PublicationStore store) {
        this.store = store;
    }

    @PostMapping(
            value = "/publications",
            consumes = {"application/xml", "text/xml"}
    )
    public ResponseEntity<PublicationStore.Submission> submit(
            @RequestParam("programmeId") String programmeId,
            @RequestParam("name") String name,
            HttpServletRequest request
    ) throws IOException, SQLException {

        byte[] xml = request.getInputStream()
                .readNBytes(PathwayXmlReader.MAX_XML_BYTES + 1);

        if (xml.length > PathwayXmlReader.MAX_XML_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "XML limit is 2 MB."
            );
        }

        var result = store.submit(programmeId, name, xml);

        URI location = URI.create(
                request.getContextPath()
                        + "/api/publications/jobs/"
                        + result.job().id()
        );

        return ResponseEntity
                .status(result.created()
                        ? HttpStatus.ACCEPTED
                        : HttpStatus.OK)
                .location(location)
                .body(result);
    }

    @GetMapping("/publications/jobs/{id}")
    public PublicationStore.Job job(
            @PathVariable("id") UUID id
    ) throws SQLException {
        return store.find(id).orElseThrow(
                () -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND
                )
        );
    }

    @GetMapping("/publications/jobs")
    public List<PublicationStore.Job> jobs(
            @RequestParam(
                    value = "limit",
                    defaultValue = "20"
            ) int limit
    ) throws SQLException {
        return store.recent(limit);
    }

    @PostMapping("/publications/jobs/{id}/retry")
    public PublicationStore.Job retry(
            @PathVariable("id") UUID id
    ) throws SQLException {

        if (store.find(id).isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND
            );
        }

        return store.retry(id).orElseThrow(
                () -> new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Only the latest failed request can be retried."
                )
        );
    }

    @GetMapping(
            value = "/programmes/{programmeId}/versions/{version}/xml",
            produces = "application/xml"
    )
    public ResponseEntity<byte[]> xml(
            @PathVariable("programmeId") String programmeId,
            @PathVariable("version") String version
    ) throws SQLException {

        byte[] xml = store.xml(programmeId, version)
                .orElseThrow(
                        () -> new ResponseStatusException(
                                HttpStatus.NOT_FOUND
                        )
                );

        String filename = programmeId + "-" + version + ".xml";

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_XML)
                .header(
                        "Content-Disposition",
                        ContentDisposition.attachment()
                                .filename(filename)
                                .build()
                                .toString()
                )
                .body(xml);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> invalid(
            IllegalArgumentException failure
    ) {
        return ResponseEntity.badRequest().body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.BAD_REQUEST,
                        failure.getMessage()
                )
        );
    }

    @ExceptionHandler(SQLException.class)
    public ResponseEntity<ProblemDetail> databaseFailure(
            SQLException failure
    ) {
        LoggerFactory.getLogger(RegistryController.class)
                .error("PostgreSQL operation failed", failure);

        return ResponseEntity.internalServerError().body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "Database operation failed; check the iConnector logs."
                )
        );
    }
}