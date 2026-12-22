package com.clementcombier.iconnector;

import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exposes dataset preview and native Hop project generation. */
@RestController
@RequestMapping("/api/etl")
public class HopGenerationController {
    private final HopPipelineGenerator generator =
            new HopPipelineGenerator();

    private final HopProjectWriter writer;

    public HopGenerationController(
            @Value("${iconnector.hop.project-directory:}")
            String directory
    ) {
        writer = new HopProjectWriter(directory);
    }

    @PostMapping("/preview")
    public HopPipelineGenerator.Plan preview(
            @RequestBody DatasetDefinition dataset
    ) {
        return generator.generate(dataset);
    }

    @PostMapping("/generate")
    public HopProjectWriter.Published generate(
            @RequestBody DatasetDefinition dataset
    ) throws IOException {
        return writer.publish(dataset, generator.generate(dataset));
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

    @ExceptionHandler(UnsupportedOperationException.class)
    public ResponseEntity<ProblemDetail> unconfigured(
            UnsupportedOperationException error
    ) {
        return ResponseEntity.status(
                HttpStatus.SERVICE_UNAVAILABLE
        ).body(
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        error.getMessage()
                )
        );
    }
}