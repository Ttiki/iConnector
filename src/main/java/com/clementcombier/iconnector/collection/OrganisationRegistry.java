package com.clementcombier.iconnector.collection;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Stores organisations and accounts, and performs first installation atomically. */
@Service
@Profile("postgres")
@ConditionalOnProperty(
        name = "iconnector.collection.enabled",
        havingValue = "true"
)
public class OrganisationRegistry {
    private final DataSource dataSource;
    private final PasswordEncoder passwords;

    public OrganisationRegistry(
            DataSource dataSource,
            PasswordEncoder passwords
    ) {
        this.dataSource = dataSource;
        this.passwords = passwords;
    }

    public record Organisation(
            String id,
            String name,
            boolean administrative
    ) {}

    public record Account(
            String username,
            String organisationId,
            String organisationName,
            boolean administrator
    ) {}

    /** Setup is available only while the account table is empty. */
    public boolean configured() throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return configured(connection);
        }
    }

    private boolean configured(Connection connection) throws SQLException {
        String sql = """
                SELECT EXISTS (
                    SELECT 1 FROM iconnector.collection_accounts
                )
                """;

        try (var query = connection.prepareStatement(sql);
             var rows = query.executeQuery()) {
            rows.next();
            return rows.getBoolean(1);
        }
    }

    /** Creates the administrative organisation and first account in one transaction. */
    public void install(
            String organisationId,
            String organisationName,
            String username,
            String password
    ) throws SQLException {
        if (configured()) {
            throw new IllegalStateException(
                    "Installation is already complete. Please sign in."
            );
        }

        String id = organisationId == null || organisationId.isBlank()
                ? newId()
                : organisationId;

        DatasetSchema.identifier(id, "Organisation ID");

        String name = name(organisationName);
        String login = username(username);
        String hash = encode(password);

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);

            try {
                String lockSql = """
                        SELECT id
                        FROM iconnector.collection_installation
                        WHERE id = 1
                        FOR UPDATE
                        """;

                try (var lock = connection.prepareStatement(lockSql);
                     var rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        throw new IllegalStateException(
                                "Installation state is missing."
                        );
                    }
                }

                // Recheck after locking so simultaneous requests cannot both install.
                if (configured(connection)) {
                    throw new IllegalStateException(
                            "Installation is already complete. Please sign in."
                    );
                }

                String organisationSql = """
                        INSERT INTO iconnector.collection_organisations (id, name)
                        VALUES (?, ?)
                        ON CONFLICT (id)
                        DO UPDATE SET name = EXCLUDED.name
                        """;

                try (var insert = connection.prepareStatement(organisationSql)) {
                    insert.setString(1, id);
                    insert.setString(2, name);
                    insert.executeUpdate();
                }

                insertAccount(connection, login, hash, id, true);

                String installationSql = """
                        UPDATE iconnector.collection_installation
                        SET administrative_organisation_id = ?
                        WHERE id = 1
                        """;

                try (var update = connection.prepareStatement(installationSql)) {
                    update.setString(1, id);
                    update.executeUpdate();
                }

                connection.commit();
            } catch (SQLException | RuntimeException error) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    error.addSuppressed(rollback);
                }

                throw error;
            }
        }
    }

    public List<Organisation> organisations() throws SQLException {
        String sql = """
                SELECT o.id, o.name,
                       COALESCE(
                           o.id = i.administrative_organisation_id,
                           false
                       ) AS administrative
                FROM iconnector.collection_organisations o
                CROSS JOIN iconnector.collection_installation i
                ORDER BY o.name, o.id
                """;

        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement(sql);
             var rows = query.executeQuery()) {
            var result = new ArrayList<Organisation>();

            while (rows.next()) {
                result.add(new Organisation(
                        rows.getString("id"),
                        rows.getString("name"),
                        rows.getBoolean("administrative")
                ));
            }

            return List.copyOf(result);
        }
    }

    public Organisation createOrganisation(
            String organisationName
    ) throws SQLException {
        String id = newId();
        String name = name(organisationName);

        String sql = """
                INSERT INTO iconnector.collection_organisations (id, name)
                VALUES (?, ?)
                """;

        try (var connection = dataSource.getConnection();
             var insert = connection.prepareStatement(sql)) {
            insert.setString(1, id);
            insert.setString(2, name);
            insert.executeUpdate();

            return new Organisation(id, name, false);
        }
    }

    private static final String ACCOUNTS = """
            SELECT a.username,
                   a.organisation_id,
                   a.administrator,
                   o.name AS organisation_name
            FROM iconnector.collection_accounts a
            JOIN iconnector.collection_organisations o
                ON o.id = a.organisation_id
            """;

    public List<Account> accounts() throws SQLException {
        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement(
                     ACCOUNTS + " ORDER BY a.username"
             );
             var rows = query.executeQuery()) {
            var result = new ArrayList<Account>();

            while (rows.next()) {
                result.add(account(rows));
            }

            return List.copyOf(result);
        }
    }

    public Account createAccount(
            String username,
            String password,
            String organisationId,
            boolean administrator
    ) throws SQLException {
        String login = username(username);
        String hash = encode(password);

        DatasetSchema.identifier(organisationId, "Organisation ID");

        try (var connection = dataSource.getConnection()) {
            insertAccount(
                    connection,
                    login,
                    hash,
                    organisationId,
                    administrator
            );
        } catch (SQLException error) {
            if ("23505".equals(error.getSQLState())) {
                throw new IllegalStateException(
                        "This username already exists."
                );
            }

            if ("23503".equals(error.getSQLState())) {
                throw new IllegalArgumentException(
                        "Select an existing organisation."
                );
            }

            throw error;
        }

        return account(login);
    }

    /** Resolves ownership from the signed-in account. */
    public Account account(String username) throws SQLException {
        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement(
                     ACCOUNTS + " WHERE a.username = ?"
             )) {
            query.setString(1, username(username));

            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new AccessDeniedException(
                            "Account no longer exists."
                    );
                }

                return account(rows);
            }
        }
    }

    /** Supplies the stored password hash and roles to Spring Security. */
    public UserDetails loadUser(String username) {
        String sql = """
                SELECT username, password_hash, administrator
                FROM iconnector.collection_accounts
                WHERE username = ?
                """;

        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement(sql)) {
            String login = username == null
                    ? ""
                    : username.strip().toLowerCase(Locale.ROOT);

            query.setString(1, login);

            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new UsernameNotFoundException(
                            "Account not found."
                    );
                }

                String[] roles = rows.getBoolean("administrator")
                        ? new String[]{"DESIGNER", "ADMIN"}
                        : new String[]{"DESIGNER"};

                return User.withUsername(rows.getString("username"))
                        .password(rows.getString("password_hash"))
                        .roles(roles)
                        .build();
            }
        } catch (SQLException error) {
            throw new InternalAuthenticationServiceException(
                    "Unable to read accounts.",
                    error
            );
        }
    }

    private void insertAccount(
            Connection connection,
            String username,
            String hash,
            String organisation,
            boolean administrator
    ) throws SQLException {
        String sql = """
                INSERT INTO iconnector.collection_accounts
                    (username, password_hash, organisation_id, administrator)
                VALUES (?, ?, ?, ?)
                """;

        try (var insert = connection.prepareStatement(sql)) {
            insert.setString(1, username);
            insert.setString(2, hash);
            insert.setString(3, organisation);
            insert.setBoolean(4, administrator);
            insert.executeUpdate();
        }
    }

    private Account account(ResultSet rows) throws SQLException {
        return new Account(
                rows.getString("username"),
                rows.getString("organisation_id"),
                rows.getString("organisation_name"),
                rows.getBoolean("administrator")
        );
    }

    private static String newId() {
        return "org_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String name(String value) {
        if (value == null
                || value.isBlank()
                || value.length() > 120
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "Organisation name must contain 1–120 printable characters."
            );
        }

        return value.strip();
    }

    private static String username(String value) {
        if (value == null
                || !value.strip().matches("[A-Za-z0-9._@+-]{1,128}")) {
            throw new IllegalArgumentException(
                    "Enter a username or email address of 1–128 characters."
            );
        }

        return value.strip().toLowerCase(Locale.ROOT);
    }

    private String encode(String password) {
        if (password == null
                || password.length() < 12
                || password.length() > 64
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException(
                    "Password must contain 12–64 characters "
                            + "and at most 72 UTF-8 bytes."
            );
        }

        return passwords.encode(password);
    }
}