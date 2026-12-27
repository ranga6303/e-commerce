package com.ramaking.demo.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class FlywayMigrationIT {

    private static final String ADMIN_USER = "root";

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("migration_runner")
            .withUsername("migration_user")
            .withPassword("migration_password");

    private String database;
    private String jdbcUrl;

    @BeforeEach
    void createIsolatedDatabase() throws SQLException {
        database = "migration_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(serverUrl(), ADMIN_USER, MYSQL.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + database + "`");
        }
        jdbcUrl = serverUrl() + database + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8";
    }

    @AfterEach
    void dropIsolatedDatabase() throws SQLException {
        try (Connection connection = DriverManager.getConnection(serverUrl(), ADMIN_USER, MYSQL.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
        }
    }

    @Test
    void migratesEmptyDatabaseToLatestSchemaAndValidatesStructure() {
        Flyway flyway = migrateToLatest();

        assertThat(currentVersion()).isEqualTo("10");
        assertThat(indexExists("auth_sessions", "idx_auth_sessions_family")).isTrue();
        assertThat(count("products")).isEqualTo(3);
        assertThat(count("flyway_schema_history")).isEqualTo(11);
        flyway.validate();

        assertThat(columnLength("payments", "status")).isEqualTo(40);
        assertThat(columnExists("payments", "gateway_receipt")).isTrue();
        assertThat(columnExists("payments", "gateway_operation_started_at")).isTrue();
        assertThat(columnExists("payments", "gateway_reconciliation_deadline")).isTrue();
        assertThat(indexExists("payments", "idx_payments_gateway_reconciliation")).isTrue();
        assertThat(foreignKeyExists("payments", "fk_payments_order")).isTrue();
        assertThat(foreignKeyExists("order_items", "fk_order_items_order")).isTrue();
        assertThat(uniqueConstraintExists("processed_webhook_events", "uk_processed_webhook_provider_event"))
                .isTrue();
        assertThat(indexExists("orders", "idx_orders_customer_cursor")).isTrue();
        assertThat(columnExists("order_items", "cart_item_id")).isTrue();
        assertThat(columnExists("order_items", "cart_item_version")).isTrue();
        assertThat(indexExists("order_items", "idx_order_items_cart_snapshot")).isTrue();
    }

    @Test
    void upgradesV1PreservingHistoricalRecordsAndBackfillsWebhookEvents() throws SQLException {
        migrateTo(MigrationVersion.fromVersion("1"));
        insertHistoricalRecords();

        migrateToLatest();

        assertThat(countWhere("customers", "email = 'historical@example.test'")) .isEqualTo(1);
        assertThat(countWhere("products", "title = 'Historical Product'")) .isEqualTo(1);
        assertThat(countWhere("orders", "id = UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000010')"))
                .isEqualTo(1);
        assertThat(countWhere("payments", "razorpay_event_id = 'historical-event'")) .isEqualTo(1);
        assertThat(countWhere("processed_webhook_events", "event_id = 'historical-event'")) .isEqualTo(1);
        assertThat(value("SELECT processing_outcome FROM processed_webhook_events "
                + "WHERE event_id = 'historical-event'")) .isEqualTo("CAPTURED");
    }

    @Test
    void appliesV3StatusExpansionAndV5GatewayFieldsFromIntermediateVersion() throws SQLException {
        migrateTo(MigrationVersion.fromVersion("2"));
        insertHistoricalRecords();
        assertThat(columnLength("payments", "status")).isEqualTo(20);

        migrateToLatest();

        assertThat(columnLength("payments", "status")).isEqualTo(40);
        execute("UPDATE payments SET status = 'CAPTURED_REQUIRES_RECONCILIATION' "
                + "WHERE razorpay_event_id = 'historical-event'");
        assertThat(value("SELECT status FROM payments WHERE razorpay_event_id = 'historical-event'"))
                .isEqualTo("CAPTURED_REQUIRES_RECONCILIATION");
        assertThat(columnExists("payments", "gateway_reconciliation_deadline")).isTrue();
        assertThat(indexExists("payments", "idx_payments_gateway_reconciliation")).isTrue();
    }

    @Test
    void upgradesV5ToV6AddingNullableCartSnapshotColumns() throws SQLException {
        migrateTo(MigrationVersion.fromVersion("5"));

        assertThat(columnExists("order_items", "cart_item_id")).isFalse();
        assertThat(columnExists("order_items", "cart_item_version")).isFalse();

        migrateToLatest();

        assertThat(columnExists("order_items", "cart_item_id")).isTrue();
        assertThat(columnExists("order_items", "cart_item_version")).isTrue();
        assertThat(indexExists("order_items", "idx_order_items_cart_snapshot")).isTrue();
        assertThat(currentVersion()).isEqualTo("10");
    }

    @Test
    void upgradesV8ToV9PreservingCustomersAndFinancialHistoryWithoutVerifyingLegacyAccounts() throws SQLException {
        migrateTo(MigrationVersion.fromVersion("8"));
        insertHistoricalRecords();

        migrateToLatest();

        assertThat(value("SELECT BIN_TO_UUID(id) FROM customers WHERE email = 'historical@example.test'"))
                .isEqualTo("018e1a1a-1a1a-7001-8001-000000000011");
        assertThat(value("SELECT password_hash FROM customers WHERE email = 'historical@example.test'"))
                .isEqualTo("hash");
        assertThat(value("SELECT email_verified FROM customers WHERE email = 'historical@example.test'"))
                .isEqualTo(false);
        assertThat(countWhere("orders", "id = UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000010')"))
                .isEqualTo(1);
        assertThat(countWhere("payments", "razorpay_event_id = 'historical-event'"))
                .isEqualTo(1);
    }

    @Test
    void upgradesV9SessionsWithoutMergingDevicesOrRestoringRevokedSessions() throws SQLException {
        migrateTo(MigrationVersion.fromVersion("9"));
        insertHistoricalRecords();
        execute("INSERT INTO auth_sessions (id, customer_id, refresh_token_hash, expires_at, revoked_at) "
                + "SELECT UUID_TO_BIN(UUID()), id, SHA2('first', 256), NOW() + INTERVAL 1 DAY, NULL FROM customers "
                + "WHERE email = 'historical@example.test' UNION ALL "
                + "SELECT UUID_TO_BIN(UUID()), id, SHA2('second', 256), NOW() + INTERVAL 1 DAY, NOW() FROM customers "
                + "WHERE email = 'historical@example.test'");

        migrateToLatest().validate();

        assertThat(countWhere("auth_sessions", "family_id = id")).isEqualTo(2);
        assertThat(countWhere("auth_sessions", "refresh_token_hash = SHA2('second', 256) AND revoked_at IS NOT NULL"))
                .isEqualTo(1);
        assertThat(countWhere("auth_sessions", "refresh_token_hash = SHA2('first', 256) AND revoked_at IS NULL"))
                .isEqualTo(1);
    }

    @Test
    void repeatedMigrationExecutionIsValidatedAndDoesNotDuplicateRepeatableSeedData() {
        Flyway flyway = migrateToLatest();
        long historyBefore = count("flyway_schema_history");
        long productsBefore = count("products");

        flyway.migrate();
        flyway.validate();

        assertThat(count("flyway_schema_history")).isEqualTo(historyBefore);
        assertThat(count("products")).isEqualTo(productsBefore);
        assertThat(countWhere("flyway_schema_history", "version IS NULL AND success = TRUE"))
                .isEqualTo(1);
    }

    private Flyway migrateToLatest() {
        Flyway flyway = configuredFlyway(null);
        flyway.migrate();
        return flyway;
    }

    private void migrateTo(MigrationVersion version) {
        configuredFlyway(version).migrate();
    }

    private Flyway configuredFlyway(MigrationVersion target) {
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(jdbcUrl, ADMIN_USER, MYSQL.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            configuration.target(target);
        }
        return configuration.load();
    }

    private void insertHistoricalRecords() throws SQLException {
        execute("INSERT INTO customers (id, name, email, password_hash, default_address) VALUES "
                + "(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000011'), 'Historical Customer', "
                + "'historical@example.test', 'hash', 'Address')");
        execute("INSERT INTO products (id, title, description, price_in_paise, stock_quantity, is_active) VALUES "
                + "(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000012'), 'Historical Product', 'Legacy', 1200, 4, TRUE)");
        execute("INSERT INTO orders (id, customer_id, total_in_paise, shipping_address_snapshot, idempotency_key, status) VALUES "
                + "(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000010'), "
                + "UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000011'), 1200, 'Address', 'historical-key', 'PAID')");
        execute("INSERT INTO payments (id, order_id, razorpay_order_id, razorpay_payment_id, razorpay_event_id, "
                + "amount_in_paise, status) VALUES "
                + "(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000013'), "
                + "UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000010'), 'gateway-order', 'gateway-payment', "
                + "'historical-event', 1200, 'CAPTURED')");
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private long count(String table) {
        return ((Number) value("SELECT COUNT(*) FROM " + table)).longValue();
    }

    private long countWhere(String table, String predicate) {
        return ((Number) value("SELECT COUNT(*) FROM " + table + " WHERE " + predicate)).longValue();
    }

    private Object value(String sql) {
        try (Connection connection = connection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getObject(1);
        } catch (SQLException exception) {
            throw new IllegalStateException("Migration assertion query failed", exception);
        }
    }

    private int columnLength(String table, String column) {
        return ((Number) value("SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + table + "' AND COLUMN_NAME = '" + column + "'"))
                .intValue();
    }

    private boolean columnExists(String table, String column) {
        return countWhere("information_schema.COLUMNS", "TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + table
                + "' AND COLUMN_NAME = '" + column + "'") == 1;
    }

    private boolean indexExists(String table, String index) {
        return countWhere("information_schema.STATISTICS", "TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + table
                + "' AND INDEX_NAME = '" + index + "'") > 0;
    }

    private boolean foreignKeyExists(String table, String constraint) {
        return countWhere("information_schema.TABLE_CONSTRAINTS", "CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = '"
                + table + "' AND CONSTRAINT_NAME = '" + constraint + "' AND CONSTRAINT_TYPE = 'FOREIGN KEY'") == 1;
    }

    private boolean uniqueConstraintExists(String table, String constraint) {
        return countWhere("information_schema.TABLE_CONSTRAINTS", "CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = '"
                + table + "' AND CONSTRAINT_NAME = '" + constraint + "' AND CONSTRAINT_TYPE = 'UNIQUE'") == 1;
    }

    private String currentVersion() {
        return (String) value("SELECT version FROM flyway_schema_history WHERE version IS NOT NULL "
                + "ORDER BY installed_rank DESC LIMIT 1");
    }

    private String serverUrl() {
        return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getFirstMappedPort() + "/";
    }

    private Connection connection() {
        try {
            return DriverManager.getConnection(jdbcUrl, ADMIN_USER, MYSQL.getPassword());
        } catch (SQLException exception) {
            throw new IllegalStateException("Migration test connection failed", exception);
        }
    }
}
