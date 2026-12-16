package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.EditorBrowser;
import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** 在隔离 PostgreSQL 上验证用量、权限、盘点和入队并发。模型调用使用本地模拟供应商。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "yulight.auth.username=usage-admin", "yulight.auth.registration-enabled=true",
        "yulight.usage.admins=usage-admin", "yulight.usage.model-enforced=true",
        "yulight.usage.generation-daily-limit=2", "yulight.usage.plan-daily-limit=1",
        "yulight.usage.storage-enforced=true", "yulight.usage.storage-limit-bytes=1048576",
        "yulight.provider.type=mock", "yulight.storage.type=local",
        "yulight.jobs.enabled=true", "yulight.jobs.poll-delay-ms=75"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class UsageIntegrationTest {
    private static final String ADMIN = "usage-admin";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String SCHEMA = "usage_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final Path OBJECTS = Path.of("../.build/workflow-assets", SCHEMA).toAbsolutePath().normalize();
    private static final long STORAGE_LIMIT = 1_048_576;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String USAGE = "/usage";
    private static final String ACCOUNTS = USAGE + "/admin/accounts";
    private static final String INVENTORY = USAGE + "/admin/storage-inventory";

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("yulight.auth.password", () -> PASSWORD);
        properties.add("yulight.storage.local-root", OBJECTS::toString);
        EditorWorkflowIntegrationTest.configureDatabase(properties, SCHEMA);
    }

    @LocalServerPort
    private int port;
    @Autowired
    private AssetService assets;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;

    private final String owner = "Usage" + UUID.randomUUID().toString().substring(0, 8);
    private EditorBrowser account;

    @BeforeEach
    void openAccount() throws Exception {
        account = new EditorBrowser(port);
        account.loadCsrf();
        body(account.post("/auth/register", Map.of("username", owner, "password", PASSWORD), null, true), 201);
        assertThat(account.login(owner, PASSWORD).statusCode()).isEqualTo(204);
        account.loadCsrf();
    }

    @Test
    void usageIsPrivateAndOnlyAnExplicitAdministratorCanInventory() throws Exception {
        assertThat(new EditorBrowser(port).get(USAGE).statusCode()).isEqualTo(401);
        var personal = body(account.get(USAGE), 200);
        assertThat(personal.path("owner").asString()).isEqualTo(owner);
        assertThat(personal.path("admin").asBoolean()).isFalse();
        assertThat(personal.at("/models/generationDailyLimit").asInt()).isEqualTo(2);
        assertThat(personal.at("/models/planDailyLimit").asInt()).isEqualTo(1);
        assertThat(personal.at("/storage/limitBytes").asLong()).isEqualTo(STORAGE_LIMIT);

        assertThat(body(account.get(ACCOUNTS), 403).path("code").asString()).isEqualTo("USAGE_ADMIN_REQUIRED");
        var selection = Map.of("owner", owner);
        assertThat(body(account.post(INVENTORY, selection, null, true), 403).path("code").asString())
                .isEqualTo("USAGE_ADMIN_REQUIRED");
        var admin = admin();
        assertThat(body(admin.get(USAGE), 200).path("admin").asBoolean()).isTrue();
        assertThat(admin.post(INVENTORY, selection, null, false).statusCode()).isEqualTo(403);
        var list = body(admin.get(ACCOUNTS), 200);
        assertThat(list.path("items").valueStream().map(row -> row.path("owner").asString()))
                .contains(owner, ADMIN);
        assertThat(admin.post(INVENTORY, Map.of("owner", owner + "Wrong"), null, true).statusCode())
                .isEqualTo(404);
    }

    @Test
    void inventoryMeasuresMetadataAcrossPagesAndKeepsMissingObjectsUnknownUntilRetried() throws Exception {
        byte[] png = png(6);
        UUID original = assets.create(owner, png).id();
        for (int i = 0; i < 8; i++) {
            assets.create(owner, png);
        }
        jdbc.update("UPDATE asset SET byte_size = NULL WHERE owner_id = ?", owner);
        String missingKey = UUID.randomUUID() + ".png";
        jdbc.update("""
                INSERT INTO asset(id, owner_id, object_key, media_type, width, height, sha256)
                VALUES (?, ?, ?, 'image/png', 6, 6, repeat('0', 64))
                """, new UUID(0, 1), owner, missingKey);
        var status = body(account.get(USAGE), 200).path("storage");
        assertThat(status.path("unknown").asInt()).isEqualTo(10);
        assertThat(status.path("bytes").asLong()).isZero();
        assertThat(account.get("/assets/" + original + "/content").statusCode()).isEqualTo(200);
        var unmeasured = upload(png, UUID.randomUUID().toString(), 507);
        assertThat(unmeasured.path("code").asString()).isEqualTo("STORAGE_INVENTORY_REQUIRED");

        var admin = admin();
        var first = body(admin.post(INVENTORY, Map.of("owner", owner), null, true), 200);
        assertThat(first.path("scanned").asInt()).isEqualTo(8);
        assertThat(first.path("measured").asInt()).isEqualTo(7);
        assertThat(first.path("failed").asInt()).isEqualTo(1);
        String next = first.path("nextCursor").asString();
        assertThat(next).isNotBlank();
        var second = body(admin.post(INVENTORY, Map.of("owner", owner, "after", next), null, true), 200);
        assertThat(second.path("scanned").asInt()).isEqualTo(2);
        assertThat(second.path("measured").asInt()).isEqualTo(2);
        assertThat(second.path("nextCursor").isNull() || second.path("nextCursor").isMissingNode()).isTrue();
        status = body(account.get(USAGE), 200).path("storage");
        assertThat(status.path("unknown").asInt()).isEqualTo(1);
        assertThat(status.path("bytes").asLong()).isEqualTo(9L * png.length);

        // 只在测试目录补上刚才缺失的自制素材，重新从第一页盘点。
        Files.write(OBJECTS.resolve(missingKey), png);
        assertThat(body(admin.post(INVENTORY, Map.of("owner", owner), null, true), 200).path("measured").asInt())
                .isEqualTo(1);
        upload(png, UUID.randomUUID().toString(), 201);
        status = body(account.get(USAGE), 200).path("storage");
        assertThat(status.path("unknown").asInt()).isZero();
        assertThat(status.path("bytes").asLong()).isEqualTo(11L * png.length);
    }

    @Test
    void uploadCannotExceedStorageButExistingWorksRemainReadableAndReusable() throws Exception {
        byte[] image = png(512);
        assertThat((long) image.length).isBetween(STORAGE_LIMIT / 2 + 1, STORAGE_LIMIT);
        String key = UUID.randomUUID().toString();
        var uploaded = upload(image, key, 201);
        String asset = uploaded.path("id").asString();
        var original = body(account.post("/projects", Map.of("assetId", asset, "title", "保留作品"), null, true), 201);
        String path = "/projects/" + original.path("id").asString();

        assertThat(upload(image, key, 201)).isEqualTo(uploaded);
        var full = upload(image, UUID.randomUUID().toString(), 507);
        assertThat(full.path("code").asString()).isEqualTo("STORAGE_LIMIT_REACHED");
        assertThat(body(account.get(path), 200)).isEqualTo(original);
        assertThat(account.get("/assets/" + asset + "/content").statusCode()).isEqualTo(200);
        var reused = body(account.post(path + "/layers",
                Map.of("assetId", asset, "baseRevision", 1, "name", "复用原件"), null, true), 200);
        assertThat(reused.at("/document/layers/1/assetId").asString()).isEqualTo(asset);
        var status = body(account.get(USAGE), 200).path("storage");
        assertThat(status.path("assets").asInt()).isEqualTo(1);
        assertThat(status.path("bytes").asLong()).isEqualTo(image.length);
    }

    @Test
    void concurrentGenerationSpendsQuotaOnceAndSameKeyReplaysAfterReachingLimit() throws Exception {
        Map<String, Object> request = Map.of("prompt", "测试用青山", "count", 2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> submitGeneration(request, ready, start));
            var right = pool.submit(() -> submitGeneration(request, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var attempts = List.of(left.get(18, TimeUnit.SECONDS), right.get(18, TimeUnit.SECONDS));
            assertThat(attempts.stream().map(attempt -> attempt.response().statusCode()))
                    .containsExactlyInAnyOrder(202, 429);
            var accepted = attempts.stream().filter(attempt -> attempt.response().statusCode() == 202)
                    .findFirst().orElseThrow();
            var denied = attempts.stream().filter(attempt -> attempt.response().statusCode() == 429)
                    .findFirst().orElseThrow();
            assertThat(body(denied.response(), 429).path("code").asString()).isEqualTo("MODEL_QUOTA_EXCEEDED");
            var started = body(accepted.response(), 202);
            var replay = body(account.post("/generations", request, accepted.key(), true), 202);
            assertThat(replay).isEqualTo(started);
            String run = "/runs/" + started.path("runId").asString();
            await().atMost(Duration.ofSeconds(18)).pollInterval(Duration.ofMillis(100)).until(
                    () -> body(account.get(run), 200), snapshot -> "SUCCEEDED".equals(snapshot.path("status").asString()));
        }
        var models = body(account.get(USAGE), 200).path("models");
        assertThat(models.path("generationToday").asInt()).isEqualTo(2);
        assertThat(models.path("imageCount30Days").asInt()).isEqualTo(2);
        assertThat(models.path("estimatedCost30Days").asDouble()).isZero();
        assertThat(models.path("pending30Days").asInt()).isZero();
        assertThat(models.path("planToday").asInt()).isZero();
    }

    @Test
    void planQuotaIsIndependentAndReplayDoesNotSpendAnotherPlanningCall() throws Exception {
        UUID asset = assets.create(owner, png(6)).id();
        var project = body(account.post("/projects", Map.of("assetId", asset, "title", "规划额度"), null, true), 201);
        String path = "/projects/" + project.path("id").asString() + "/plans";
        var request = Map.of("baseRevision", 1, "instruction", "把当前图层重命名为封面");
        String key = UUID.randomUUID().toString();
        var first = body(account.post(path, request, key, true), 201);
        assertThat(body(account.post(path, request, key, true), 201)).isEqualTo(first);
        assertThat(body(account.post(path, request, UUID.randomUUID().toString(), true), 429).path("code").asString())
                .isEqualTo("MODEL_QUOTA_EXCEEDED");
        var models = body(account.get(USAGE), 200).path("models");
        assertThat(models.path("planToday").asInt()).isEqualTo(1);
        assertThat(models.path("generationToday").asInt()).isZero();
        assertThat(models.path("estimatedCost30Days").asDouble()).isZero();
    }

    private EditorBrowser admin() throws Exception {
        var browser = new EditorBrowser(port);
        assertThat(browser.login(ADMIN, PASSWORD).statusCode()).isEqualTo(204);
        browser.loadCsrf();
        return browser;
    }

    private JsonNode upload(byte[] bytes, String key, int status) throws Exception {
        MockHttpServletResponse response = mvc.perform(multipart("/api/v1/assets")
                .file(new MockMultipartFile("file", "sample.png", "image/png", bytes))
                .header("Idempotency-Key", key).with(user(owner)).with(csrf()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(status);
        return JSON.readTree(response.getContentAsString());
    }

    private Attempt submitGeneration(Map<String, Object> request, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("并发请求未同步启动");
        String key = UUID.randomUUID().toString();
        return new Attempt(key, account.post("/generations", request, key, true));
    }

    private record Attempt(String key, HttpResponse<String> response) { }

    private static byte[] png(int side) throws IOException {
        var image = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        var random = new Random(94);
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) image.setRGB(x, y, random.nextInt(1 << 24));
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
