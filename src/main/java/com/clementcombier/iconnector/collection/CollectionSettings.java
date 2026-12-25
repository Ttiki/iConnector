package com.clementcombier.iconnector.collection;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Enables data collection; organisations and accounts are stored in PostgreSQL. */
@ConfigurationProperties("iconnector.collection")
public record CollectionSettings(boolean enabled) {}