package com.clementcombier.iconnector;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Exposes service health and the read-only XML publication preview. */
@RestController
@RequestMapping("/api")
public class PublicationController {

    private final PublicationPlanner planner;

    public PublicationController(PublicationPlanner planner) {
        this.planner = planner;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of(
                "status", "UP",
                "service", "iConnector"
        );
    }

    @PostMapping(
            value = "/publications/preview",
            consumes = {"application/xml", "text/xml"},
            produces = "application/json"
    )
    public PublicationPlanner.Preview preview(
            @RequestParam("programmeId") String programmeId,
            @RequestParam("name") String name,
            HttpServletRequest request
    ) throws IOException {

        byte[] xml = request.getInputStream()
                .readNBytes(PathwayXmlReader.MAX_XML_BYTES + 1);

        if (xml.length > PathwayXmlReader.MAX_XML_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "XML limit is 2 MB."
            );
        }

        return planner.preview(programmeId, name, xml);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> invalidModel(
            IllegalArgumentException failure
    ) {
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                failure.getMessage()
        );

        problem.setTitle("Invalid publication request");

        return ResponseEntity.badRequest().body(problem);
    }
}