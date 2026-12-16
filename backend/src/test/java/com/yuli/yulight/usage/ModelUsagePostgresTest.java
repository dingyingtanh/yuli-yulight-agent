package com.yuli.yulight.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuli.yulight.web.ApiException;
import java.math.BigDecimal;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** 在隔离测试库用合成计量核对升级和费用换算，不调用供应商。 */
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class ModelUsagePostgresTest {
    private static final String SCHEMA = "usage_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID LEGACY_ASSET = UUID.randomUUID();
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transactions;
    private static DriverManagerDataSource migrationDatabase;

    @BeforeAll
    static void migrateFromExistingEditor() {
        String url = System.getenv("YULIGHT_EDITOR_TEST_JDBC");
        String user = System.getenv("YULIGHT_EDITOR_TEST_USERNAME");
        String password = System.getenv("YULIGHT_EDITOR_TEST_PASSWORD");
        migrationDatabase = new DriverManagerDataSource(url, user, password);
        Flyway.configure().dataSource(migrationDatabase).schemas(SCHEMA).defaultSchema(SCHEMA)
                .target("9").load().migrate();
        var scoped = new DriverManagerDataSource(url, user, password);
        scoped.setSchema(SCHEMA);
        jdbc = new JdbcTemplate(scoped);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(scoped));
        jdbc.update("""
                INSERT INTO asset(id, owner_id, object_key, media_type, width, height, sha256)
                VALUES (?, 'legacy-owner', 'example.png', 'image/png', 8, 8, repeat('0', 64))
                """, LEGACY_ASSET);
        Flyway.configure().dataSource(migrationDatabase).schemas(SCHEMA).defaultSchema(SCHEMA).load().migrate();
    }

    @AfterAll
    static void removeTestSchema() {
        if (migrationDatabase != null) new JdbcTemplate(migrationDatabase).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    @Test
    void legacyInventoryRemainsUnknownUntilMeasured() {
        assertThat(jdbc.queryForObject("SELECT object_key FROM asset WHERE id = ?", String.class, LEGACY_ASSET))
                .isEqualTo("example.png");
        assertThat(jdbc.queryForObject("SELECT byte_size FROM asset WHERE id = ?", Long.class, LEGACY_ASSET)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM model_usage WHERE owner_id = 'legacy-owner'", Long.class)).isZero();
    }

    @Test
    void priceSnapshotsUseMeasuredUnitsAndIsolateUnpricedAndPendingAttempts() {
        String owner = "synthetic-price-test";
        var originalPrices = new ModelUsage(jdbc, "dashscope", true, 20, 30, "0.20", "", "2", "4");
        UUID first = imageAttempt(originalPrices, owner);
        UUID project = UUID.randomUUID();
        UUID plan = transactions.execute(status -> originalPrices.beginPlan(owner, project, "first-plan", "configured-chat"));
        assertThatThrownBy(() -> transactions.execute(status ->
                originalPrices.beginPlan(owner, project, "first-plan", "configured-chat")))
                .isInstanceOfSatisfying(ApiException.class, failure -> assertThat(failure.code()).isEqualTo("PLAN_ALREADY_SUBMITTED"));

        var newPrices = new ModelUsage(jdbc, "dashscope", true, 20, 30, "0.90", "", "99", "99");
        newPrices.finishImage(first, 2);
        newPrices.finishImage(first, 3);
        newPrices.finishPlan(plan, 125_000, 25_000);
        imageAttempt(newPrices, owner);
        var unpriced = new ModelUsage(jdbc, "dashscope", true, 20, 30, "", "", "", "");
        unpriced.finishImage(imageAttempt(unpriced, owner), 1);

        var summary = newPrices.summary(owner);
        assertThat(summary.generationToday()).isEqualTo(6);
        assertThat(summary.planToday()).isEqualTo(1);
        assertThat(summary.imageCount30Days()).isEqualTo(3);
        assertThat(summary.promptTokens30Days()).isEqualTo(125_000);
        assertThat(summary.completionTokens30Days()).isEqualTo(25_000);
        assertThat(summary.estimatedCost30Days()).isEqualByComparingTo(new BigDecimal("0.75"));
        assertThat(summary.pending30Days()).isEqualTo(1);
        assertThat(summary.unpriced30Days()).isEqualTo(1);
    }

    private UUID imageAttempt(ModelUsage prices, String owner) {
        return transactions.execute(status -> {
            UUID run = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO run(id, owner_id, kind, payload) VALUES (?, ?, 'GENERATION', '{}'::jsonb)
                    """, run, owner);
            prices.queue(owner, ModelUsage.Kind.GENERATION, 2, run);
            return prices.startImage(owner, ModelUsage.Kind.GENERATION, 2, run, "configured-image");
        });
    }
}
