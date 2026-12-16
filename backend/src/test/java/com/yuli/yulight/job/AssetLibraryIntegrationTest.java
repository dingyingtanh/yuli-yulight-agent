package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.EditorService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 使用隔离数据库和自制图片验证素材入库、过滤、权限与跨作品复用。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"yulight.auth.username=library-test", "yulight.auth.registration-enabled=true",
                "yulight.provider.type=mock", "yulight.storage.type=local",
                "yulight.storage.local-root=../.build/workflow-assets",
                "yulight.jobs.enabled=true", "yulight.jobs.poll-delay-ms=75"})
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class AssetLibraryIntegrationTest {
    private static final String LIBRARY = "/asset-library";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String SCHEMA = "library_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("yulight.auth.password", () -> PASSWORD);
        EditorWorkflowIntegrationTest.configureDatabase(properties, SCHEMA);
    }

    @LocalServerPort
    private int port;
    @Autowired
    private AssetService assets;
    @Autowired
    private EditorService editor;
    @Autowired
    private JdbcTemplate jdbc;

    private final String owner = "Library" + UUID.randomUUID().toString().substring(0, 8);
    private Browser client;

    @BeforeEach
    void registerAccount() throws Exception {
        client = new Browser(port);
        client.loadCsrf();
        assertThat(client.post("/auth/register", Map.of("username", owner, "password", PASSWORD), null, true)
                .statusCode()).isEqualTo(201);
        client.login(owner);
    }

    @Test
    void uploadKeepsTheOriginalFilenameAndSearchTreatsPercentAndUnderscoreLiterally() throws Exception {
        byte[] original = png();
        String key = UUID.randomUUID().toString();
        var upload = body(client.upload("photos/Promo%_Tea.PNG", original, key), 201);
        String id = upload.path("id").asString();
        assertThat(body(client.upload("photos/Promo%_Tea.PNG", original, key), 201)).isEqualTo(upload);
        body(client.upload("PromoXXTea.PNG", original, UUID.randomUUID().toString()), 201);
        assertThat(ids(body(client.get(LIBRARY), 200))).hasSize(2);

        var result = body(client.get(LIBRARY + "?query=" + encode("promo%_tea")), 200);
        assertThat(ids(result)).containsExactly(id);
        var entry = result.at("/items/0");
        assertThat(entry.path("originalFilename").asString()).isEqualTo("Promo%_Tea.PNG");
        assertThat(entry.path("source").asString()).isEqualTo("UPLOAD");
        assertThat(entry.path("width").asInt()).isEqualTo(6);
        assertThat(entry.path("height").asInt()).isEqualTo(5);
        assertThat(entry.path("contentUrl").asString()).isEqualTo("/api/v1/assets/" + id + "/content");
    }

    @Test
    void manuallyIncludedLayerIsReusableAndMetadataWritesDoNotReplaceOmittedFields() throws Exception {
        UUID source = assets.createProcessed(owner, image()).id();
        UUID intermediate = assets.createProcessed(owner, image()).id();
        var original = editor.create(owner, source, "旧画布");
        String path = LIBRARY + "/" + source;
        assertThat(ids(body(client.get(LIBRARY), 200))).isEmpty();
        body(client.post(path + "/metadata", Map.of("favorite", true), null, true), 404);

        var entry = body(client.post(path + "/include", Map.of("name", "旧茶盒图层"), null, true), 200);
        assertThat(entry.path("source").asString()).isEqualTo("UNKNOWN");
        assertThat(entry.path("name").asString()).isEqualTo("旧茶盒图层");
        assertThat(entry.path("category").isNull() || entry.path("category").isMissingNode()).isTrue();

        var favorite = Map.of("favorite", true);
        String key = UUID.randomUUID().toString();
        var saved = body(client.post(path + "/metadata", favorite, key, true), 200);
        assertThat(saved.path("favorite").asBoolean()).isTrue();
        var categorized = body(client.post(path + "/metadata", Map.of("category", "商品包装"), null, true), 200);
        assertThat(categorized.path("favorite").asBoolean()).isTrue();
        assertThat(categorized.path("category").asString()).isEqualTo("商品包装");
        assertThat(body(client.post(path + "/metadata", favorite, key, true), 200)).isEqualTo(saved);
        body(client.post(path + "/metadata", Map.of("favorite", false), key, true), 409);
        assertThat(body(client.post(path + "/include", Map.of("name", "替换旧名称"), null, true), 200))
                .isEqualTo(categorized);
        var page = body(client.get(LIBRARY + "?favoritesOnly=true&category=" + encode("商品包装")), 200);
        assertThat(ids(page)).containsExactly(source.toString()).doesNotContain(intermediate.toString());
        assertThat(page.path("categories").valueStream().map(JsonNode::asString)).contains("商品包装");
        assertThat(ids(body(client.get(LIBRARY + "?uncategorized=true"), 200))).isEmpty();
        var cleared = body(client.post(path + "/metadata", Map.of("category", ""), null, true), 200);
        assertThat(cleared.path("favorite").asBoolean()).isTrue();
        assertThat(ids(body(client.get(LIBRARY + "?uncategorized=true&favoritesOnly=true"), 200)))
                .containsExactly(source.toString());
        body(client.post(path + "/metadata", Map.of("favorite", false), null, true), 200);
        assertThat(ids(body(client.get(LIBRARY + "?favoritesOnly=true"), 200))).isEmpty();

        var created = body(client.post("/projects", Map.of("assetId", source, "title", "从素材新建"), null, true), 201);
        String target = "/projects/" + created.path("id").asString();
        assertThat(created.at("/document/layers/0/assetId").asString()).isEqualTo(source.toString());
        var added = body(client.post(target + "/layers",
                Map.of("assetId", source, "name", "复用素材", "baseRevision", 1), null, true), 200);
        assertThat(added.path("revision").asLong()).isEqualTo(2);
        assertThat(added.at("/document/layers/1/assetId").asString()).isEqualTo(source.toString());
        body(client.post(target + "/layers", Map.of("assetId", source, "name", "旧修订", "baseRevision", 1),
                null, true), 409);
        assertThat(editor.get(owner, original.id())).isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset WHERE owner_id = ?", Integer.class, owner))
                .isEqualTo(2);
    }

    @Test
    void protectsTheLibraryAndItsWritesWithSessionOwnershipAndCsrf() throws Exception {
        var anonymous = new Browser(port);
        body(anonymous.get(LIBRARY), 401);
        var other = new Browser(port);
        other.login("library-test");
        String privateId = body(other.upload("private-fixture.png", png(), null), 201).path("id").asString();
        UUID ownId = assets.createProcessed(owner, image()).id();
        var include = Map.of("name", "本人素材");
        assertThat(client.post(LIBRARY + "/" + ownId + "/include", include, null, false).statusCode())
                .isEqualTo(403);
        body(client.post(LIBRARY + "/" + ownId + "/include", include, null, true), 200);
        assertThat(client.post(LIBRARY + "/" + ownId + "/metadata", Map.of("favorite", true), null, false)
                .statusCode()).isEqualTo(403);
        assertThat(ids(body(client.get(LIBRARY), 200))).containsExactly(ownId.toString());
        assertThat(ids(body(other.get(LIBRARY), 200))).containsExactly(privateId);
        body(client.post(LIBRARY + "/" + privateId + "/include", include, null, true), 404);
        body(client.post(LIBRARY + "/" + privateId + "/metadata", Map.of("favorite", true), null, true), 404);
        body(client.get("/assets/" + privateId + "/content"), 404);
    }

    @Test
    void successfulMockGenerationRegistersCandidateWithoutShowingIntermediateAssets() throws Exception {
        var intermediate = assets.createProcessed(owner, image()).id();
        var started = body(client.post("/generations", Map.of("prompt", "紫色山谷测试图", "count", 1), null, true), 202);
        var done = await().atMost(Duration.ofSeconds(18)).pollInterval(Duration.ofMillis(100)).until(
                () -> body(client.get("/runs/" + started.path("runId").asString()), 200),
                result -> "SUCCEEDED".equals(result.path("status").asString()));
        var page = body(client.get(LIBRARY), 200);
        assertThat(ids(page)).containsExactly(done.at("/assetIds/0").asString())
                .doesNotContain(intermediate.toString());
        assertThat(page.at("/items/0/source").asString()).isEqualTo("GENERATED");
    }

    @Test
    void pagesTiedTimestampsWithoutRepeatingOrSkippingRows() throws Exception {
        var fixtures = IntStream.rangeClosed(1, 53)
                .mapToObj(number -> new UUID(0, number))
                .toList();
        jdbc.batchUpdate("""
                INSERT INTO asset(id, owner_id, object_key, media_type, width, height, sha256, created_at,
                                  library_source, library_name)
                VALUES (?, ?, ?, 'image/png', 6, 5, repeat('0', 64), TIMESTAMPTZ '2026-01-01 00:00:00+00',
                        'UNKNOWN', '同时间样图')
                """, fixtures.stream().map(id -> new Object[]{id, owner, "fixture-" + id}).toList());
        String path = LIBRARY + "?query=" + encode("同时间样图");
        List<String> collected = new ArrayList<>();
        var first = body(client.get(path), 200);
        assertThat(ids(first)).hasSize(24);
        collected.addAll(ids(first));
        String cursor = encode(first.path("nextCursor").asString());
        body(client.get(path + "&favoritesOnly=true&before=" + cursor), 400);
        var second = body(client.get(path + "&before=" + cursor), 200);
        assertThat(ids(second)).hasSize(24);
        collected.addAll(ids(second));
        var last = body(client.get(path + "&before=" + encode(second.path("nextCursor").asString())), 200);
        assertThat(ids(last)).hasSize(5);
        assertThat(last.path("nextCursor").isNull() || last.path("nextCursor").isMissingNode()).isTrue();
        collected.addAll(ids(last));
        assertThat(collected).containsExactlyElementsOf(fixtures.reversed().stream().map(UUID::toString).toList());
        body(client.get(path + "&before=not-a-cursor"), 400);
    }

    @Test
    void migrationBackfillsOnlyCompletedGenerationResultsBelongingToTheSameAccount() {
        String schema = "library_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("YULIGHT_EDITOR_TEST_JDBC");
        var isolated = new DriverManagerDataSource(url, System.getenv("YULIGHT_EDITOR_TEST_USERNAME"),
                System.getenv("YULIGHT_EDITOR_TEST_PASSWORD"));
        Flyway.configure().dataSource(isolated).schemas(schema).defaultSchema(schema).target("8").load().migrate();
        isolated.setSchema(schema);
        var old = new JdbcTemplate(isolated);
        var generated = legacyAsset(old, owner);
        var unknown = legacyAsset(old, owner);
        var otherOwner = legacyAsset(old, "foreign");
        var editResult = legacyAsset(old, owner);
        var failed = legacyAsset(old, owner);
        old.update("""
                INSERT INTO run(id, owner_id, kind, status, payload, asset_ids)
                VALUES (?, ?, 'GENERATION', 'SUCCEEDED', '{}', jsonb_build_array(?::text, ?::text))
                """, UUID.randomUUID(), owner, generated.toString(), otherOwner.toString());
        old.update("""
                INSERT INTO run(id, owner_id, kind, status, payload, asset_ids)
                VALUES (?, ?, 'REGION_LOCAL', 'SUCCEEDED', '{}', jsonb_build_array(?::text)),
                       (?, ?, 'GENERATION', 'FAILED', '{}', jsonb_build_array(?::text))
                """, UUID.randomUUID(), owner, editResult.toString(), UUID.randomUUID(), owner, failed.toString());

        Flyway.configure().dataSource(isolated).schemas(schema).defaultSchema(schema).load().migrate();
        assertThat(old.queryForList("SELECT id FROM asset WHERE library_source = 'GENERATED'", UUID.class))
                .containsExactly(generated);
        assertThat(old.queryForList("SELECT id FROM asset WHERE library_source IS NULL", UUID.class))
                .containsExactlyInAnyOrder(unknown, otherOwner, editResult, failed);
        assertThat(old.queryForObject("SELECT count(*) FROM run", Integer.class)).isEqualTo(3);
    }

    private static UUID legacyAsset(JdbcTemplate jdbc, String owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO asset(id, owner_id, object_key, media_type, width, height, sha256)
                VALUES (?, ?, ?, 'image/png', 6, 5, repeat('0', 64))
                """, id, owner, id.toString());
        return id;
    }

    private static List<String> ids(JsonNode page) {
        return page.path("items").valueStream().map(item -> item.path("id").asString()).toList();
    }

    private static BufferedImage image() {
        var image = new BufferedImage(6, 5, BufferedImage.TYPE_INT_RGB);
        image.setRGB(2, 2, 0xffffcc22);
        return image;
    }

    private static byte[] png() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image(), "png", bytes);
        return bytes.toByteArray();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static class Browser {
        private final int port;
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(5)).build();
        private String csrfHeader;
        private String csrfToken;

        Browser(int port) {
            this.port = port;
        }

        void loadCsrf() throws Exception {
            var csrf = body(get("/auth/csrf"), 200);
            csrfHeader = csrf.path("headerName").asString();
            csrfToken = csrf.path("token").asString();
        }

        void login(String username) throws Exception {
            loadCsrf();
            var form = HttpRequest.BodyPublishers.ofString("username=" + encode(username) + "&password=" + encode(PASSWORD));
            assertThat(send(request("/auth/login").header(csrfHeader, csrfToken)
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(form)).statusCode()).isEqualTo(204);
            loadCsrf();
        }

        HttpResponse<String> get(String path) throws Exception {
            return send(request(path).GET());
        }

        HttpResponse<String> post(String path, Object payload, String key, boolean csrf) throws Exception {
            return post(path, "application/json", HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)),
                    key, csrf);
        }

        HttpResponse<String> upload(String filename, byte[] image, String key) throws Exception {
            String boundary = UUID.randomUUID().toString();
            String start = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                    + filename + "\"\r\nContent-Type: image/png\r\n\r\n";
            var parts = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(start),
                    HttpRequest.BodyPublishers.ofByteArray(image),
                    HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
            return post("/assets", "multipart/form-data; boundary=" + boundary, parts, key, true);
        }

        private HttpResponse<String> post(String path, String contentType, HttpRequest.BodyPublisher payload,
                                          String key, boolean csrf) throws Exception {
            var request = request(path).header("Content-Type", contentType);
            if (csrf) {
                request.header(csrfHeader, csrfToken);
            }
            if (key != null) {
                request.header("Idempotency-Key", key);
            }
            return send(request.POST(payload));
        }

        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                    .timeout(Duration.ofSeconds(12));
        }

        private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
