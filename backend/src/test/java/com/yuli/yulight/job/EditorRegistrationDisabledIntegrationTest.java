package com.yuli.yulight.job;

import com.yuli.yulight.job.EditorWorkflowIntegrationTest.EditorBrowser;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;
import java.util.UUID;

import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.body;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"yulight.auth.username=editor", "yulight.provider.type=mock",
                "yulight.storage.type=local", "yulight.storage.local-root=../.build/workflow-assets",
                "yulight.jobs.enabled=false", "yulight.auth.registration-enabled=false"})
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
@Import(EditorRegistrationDisabledIntegrationTest.ExistingEditorCredentials.class)
class EditorRegistrationDisabledIntegrationTest {

    private static final String EXISTING_PASSWORD = UUID.randomUUID().toString();
    private static final String CONFIGURED_PASSWORD = UUID.randomUUID().toString();
    private static final String SCHEMA = "registration_disabled_" + UUID.randomUUID().toString().replace("-", "");

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void account(DynamicPropertyRegistry properties) {
        properties.add("yulight.auth.password", () -> CONFIGURED_PASSWORD);
        EditorWorkflowIntegrationTest.configureDatabase(properties, SCHEMA);
    }

    @Test
    void disablesRegistrationAndPreservesExistingEditorCredentials() throws Exception {
        var browser = new EditorBrowser(port);
        assertThat(body(browser.get("/auth/options"), 200).get("registrationEnabled").booleanValue()).isFalse();
        browser.loadCsrf();
        var account = Map.of("username", "DisabledMember", "password", UUID.randomUUID().toString());
        assertThat(browser.post("/auth/register", account, null, true).statusCode()).isEqualTo(403);
        assertThat(browser.login("editor", CONFIGURED_PASSWORD).statusCode()).isEqualTo(401);
        assertThat(browser.login("editor", EXISTING_PASSWORD).statusCode()).isEqualTo(204);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ExistingEditorCredentials {

        @Bean
        FlywayMigrationStrategy existingEditorCredentials() {
            return flyway -> {
                Flyway.configure().configuration(flyway.getConfiguration()).target("4").load().migrate();
                var database = new JdbcTemplate(flyway.getConfiguration().getDataSource());
                database.update("""
                        INSERT INTO request_deduplication(owner_id, scope, request_key, payload_sha)
                        VALUES ('LegacyMember', 'migration-test', 'historical-request', repeat('0', 64))
                        """);

                Flyway.configure().configuration(flyway.getConfiguration()).target("5").load().migrate();
                assertThat(database.queryForObject(
                        "SELECT checksum FROM flyway_schema_history WHERE version = '5'", Integer.class))
                        .isEqualTo(1157607103);
                String passwordHash = "{bcrypt}" + new BCryptPasswordEncoder().encode(EXISTING_PASSWORD);
                assertThat(database.update("UPDATE editor_account SET login_key = ?, password_hash = ? WHERE username = ?",
                        "editor", passwordHash, "editor")).isEqualTo(1);
                database.update("INSERT INTO editor_account(username, login_key, password_hash) VALUES (?, ?, ?)",
                        "RegisteredMember", "registeredmember", passwordHash);
                database.update("""
                        INSERT INTO request_deduplication(owner_id, scope, request_key, payload_sha)
                        VALUES ('RegisteredMember', 'migration-test', 'registered-request', repeat('0', 64))
                        """);

                flyway.migrate();
                flyway.validate();
                assertThat(database.queryForObject(
                        "SELECT legacy_owner FROM editor_account WHERE username = 'LegacyMember'", Boolean.class)).isTrue();
                assertThat(database.queryForObject(
                        "SELECT legacy_owner FROM editor_account WHERE username = 'RegisteredMember'", Boolean.class)).isFalse();
                assertThat(database.queryForObject(
                        "SELECT password_hash FROM editor_account WHERE username = 'RegisteredMember'", String.class))
                        .isEqualTo(passwordHash);
            };
        }
    }
}
