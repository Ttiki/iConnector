package com.clementcombier.iconnector.collection;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.security.access.AccessDeniedException;

/** Configures the initial collection accounts and their organisation membership. */
@ConfigurationProperties("iconnector.collection")
public record CollectionSettings(
        boolean enabled,
        List<Account> accounts
) {
    public record Account(
            String username,
            String password,
            String organisationId,
            boolean administrator
    ) {
        @Override
        public String toString() {
            return "Account[username=" + username
                    + ", organisationId=" + organisationId + "]";
        }
    }

    public CollectionSettings {
        accounts = accounts == null ? List.of() : List.copyOf(accounts);

        if (enabled) {
            if (accounts.isEmpty()) {
                throw new IllegalArgumentException(
                        "Configure at least one collection account."
                );
            }

            var names = new HashSet<String>();

            for (Account account : accounts) {
                if (account.username() == null
                        || !account.username().matches("[A-Za-z0-9._@+-]{1,128}")
                        || !names.add(account.username())) {
                    throw new IllegalArgumentException(
                            "Collection usernames must be valid and unique."
                    );
                }

                if (account.password() == null
                        || account.password().length() < 12
                        || account.password().length() > 64
                        || account.password()
                        .getBytes(StandardCharsets.UTF_8).length > 72) {
                    throw new IllegalArgumentException(
                            "Collection passwords must contain 12–64 characters."
                    );
                }

                DatasetSchema.identifier(
                        account.organisationId(),
                        "Organisation ID"
                );
            }
        }
    }

    /** Resolves organisation ownership from the authenticated account. */
    public Account account(String username) {
        return accounts.stream()
                .filter(account -> account.username().equals(username))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException(
                        "No organisation membership is configured."
                ));
    }
}