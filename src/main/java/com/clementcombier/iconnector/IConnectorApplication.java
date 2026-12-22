package com.clementcombier.iconnector;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** Starts iConnector and wires its XML reader and publication planner. */
@SpringBootApplication
public class IConnectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(IConnectorApplication.class, args);
    }

    @Bean
    PathwayXmlReader pathwayXmlReader() {
        return new PathwayXmlReader();
    }

    @Bean
    PublicationPlanner publicationPlanner(PathwayXmlReader reader) {
        return new PublicationPlanner(reader);
    }
}