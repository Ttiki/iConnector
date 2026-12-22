package com.clementcombier.iconnector;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Enables PostgreSQL storage when the postgres profile is selected. */
@Configuration
@Profile("postgres")
public class PostgresConfiguration {

    @Bean
    PublicationStore publicationStore(
            DataSource dataSource,
            PublicationPlanner planner
    ) {
        return new PublicationStore(dataSource, planner);
    }
}