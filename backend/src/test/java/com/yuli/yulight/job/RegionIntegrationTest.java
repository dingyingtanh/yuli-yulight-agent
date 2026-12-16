package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.job.EditorWorkflowIntegrationTest.EditorBrowser;
import com.yuli.yulight.provider.ImageProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

import java.awt.image.BufferedImage;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"yulight.auth.username=region-test", "yulight.auth.registration-enabled=true",
                "yulight.provider.type=mock", "yulight.storage.type=local",
                "yulight.storage.local-root=../.build/workflow-assets",
                "yulight.jobs.enabled=true", "yulight.jobs.poll-delay-ms=75"})
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class RegionIntegrationTest {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String SCHEMA = "region_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final int BACKGROUND = 0xff295656;
    private static final int MARK = 0xffca1020;
    private static final int REPLACEMENT = 0xff457ada;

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
    @MockitoSpyBean
    private ImageProvider provider;

    private final String owner = "Region" + UUID.randomUUID().toString().substring(0, 8);
    private EditorBrowser client;
    private UUID projectId;
    private String path;
    private String runs;
    private Layer source;
    private BufferedImage original;

    @BeforeEach
    void createFixture() throws Exception {
        client = new EditorBrowser(port);
        client.loadCsrf();
        var account = Map.of("username", owner, "password", PASSWORD);
        assertThat(client.post("/auth/register", account, null, true).statusCode()).isEqualTo(201);
        assertThat(client.login(owner, PASSWORD).statusCode()).isEqualTo(204);
        client.loadCsrf();

        // 中心标记被纯色包围。角落有半透明和完全透明的彩色像素，用于检测框外 RGBA 损失。
        original = new BufferedImage(6, 6, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 6; x++) {
                original.setRGB(x, y, x >= 2 && x < 4 && y >= 2 && y < 4 ? MARK : BACKGROUND);
            }
        }
        original.setRGB(0, 0, 0x80412148);
        original.setRGB(5, 5, 0x00112233);
        var project = editor.create(owner, assets.createProcessed(owner, original).id(), "框选样图");
        projectId = project.id();
        path = "/projects/" + projectId;
        runs = path + "/region-runs";
        source = project.document().layers().getFirst();
    }

    private static Map<String, Integer> rect(int x, int y, int width, int height) {
        return Map.of("x", x, "y", y, "width", width, "height", height);
    }

    private Map<String, Object> erase(long revision) {
        return Map.of("layerId", source.id(), "baseRevision", revision, "operation", "ERASE",
                "rect", rect(2, 2, 2, 2));
    }

    private String options() {
        return path + "/region-options?layerId=" + source.id() + "&baseRevision=1";
    }

    private JsonNode candidate(String runId) {
        var result = await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(75)).until(
                () -> body(client.get("/runs/" + runId), 200),
                run -> !List.of("QUEUED", "RUNNING").contains(run.path("status").asString()));
        assertThat(result.path("status").asString()).as("候选任务 %s", result).isEqualTo("SUCCEEDED");
        assertThat(result.path("assetIds").size()).isOne();
        return result;
    }

    private String generate(Object request) throws Exception {
        return body(client.post(runs, request, UUID.randomUUID().toString(), true), 200).path("runId").asString();
    }

    private void assertHistory(int count, String sourceType, String runId) throws Exception {
        var history = body(client.get(path + "/versions"), 200);
        assertThat(history.path("items").size()).isEqualTo(count);
        var current = body(client.get(path + "/versions/" + history.path("currentVersionId").asString()), 200);
        assertThat(current.path("source").asString()).isEqualTo(sourceType);
        assertThat(current.path("runId").asString()).isEqualTo(runId);
    }

    @Test
    void eraseCanBeRecoveredThenAppliedOnceWithoutChangingTheSourceOrOutsidePixels() throws Exception {
        var before = editor.get(owner, projectId);
        var key = UUID.randomUUID().toString();
        var queued = body(client.post(runs, erase(1), key, true), 200);
        String id = queued.path("runId").asString();
        var complete = candidate(id);
        assertThat(body(client.post(runs, erase(1), key, true), 200).path("runId").asString()).isEqualTo(id);
        assertThat(body(client.post(runs, erase(2), key, true), 409).path("code").asString())
                .isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run WHERE owner_id = ?", Integer.class, owner)).isOne();
        assertThat(editor.get(owner, projectId)).isEqualTo(before);
        assertThat(body(client.get(path + "/versions"), 200).path("items").size()).isOne();
        assertThat(body(client.get("/generations"), 200).path("items").isEmpty()).isTrue();
        var options = body(client.get(options()), 200);
        assertThat(options.path("cloudEnabled").asBoolean(true)).isFalse();
        assertThat(options.at("/latest/run")).isEqualTo(complete);
        assertThat(options.at("/latest/request/operation").asString()).isEqualTo("ERASE");
        assertThat(options.at("/latest/request/layerId").asString()).isEqualTo(source.id().toString());
        for (var entry : rect(2, 2, 2, 2).entrySet()) {
            assertThat(options.at("/latest/request/rect/" + entry.getKey()).asInt()).isEqualTo(entry.getValue());
        }

        UUID candidateId = UUID.fromString(complete.at("/assetIds/0").asString());
        assertThat(candidateId).isNotEqualTo(source.assetId());
        assertThat(assets.get(owner, candidateId).contentType()).isEqualTo("image/png");
        var preview = assets.readPixels(owner, candidateId);
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 6; x++) {
                int pixel = original.getRGB(x, y);
                assertThat(preview.getRGB(x, y)).as("消除结果 (%d, %d)", x, y)
                        .isEqualTo(pixel == MARK ? BACKGROUND : pixel);
            }
        }

        String apply = runs + "/" + id + "/apply";
        String saveKey = UUID.randomUUID().toString();
        var request = Map.of("baseRevision", 1);
        var saved = body(client.post(apply, request, saveKey, true), 200);
        assertThat(body(client.post(apply, request, saveKey, true), 200)).isEqualTo(saved);
        assertThat(saved.path("revision").asLong()).isEqualTo(2);
        var after = editor.get(owner, projectId).document();
        assertThat(after.layers()).containsExactly(source.withAsset(candidateId, source.x(), source.y()));
        assertThat(assets.readPixels(owner, source.assetId()).getRGB(2, 2)).isEqualTo(MARK);
        assertHistory(2, "REGION_ERASE", id);
        assertThat(editor.history(owner, projectId, 2, true).document()).isEqualTo(before.document());
        assertThat(editor.history(owner, projectId, 3, false).document()).isEqualTo(after);
    }

    @Test
    void replacementUsesActualCanvasSelectionOnRotatedLayerAndRetainsLayerProperties() throws Exception {
        var rotated = source.transformed(6, 1, 45, 1.2, 0.9).withOpacity(0.65);
        var other = source.withIdentity(UUID.randomUUID(), "另一层").withLock(true);
        var before = new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, 12, 12, List.of(rotated, other));
        editor.commit(owner, projectId, 1, before);
        var replacement = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 3; x++) replacement.setRGB(x, y, REPLACEMENT);
        }
        UUID asset = assets.createProcessed(owner, replacement).id();
        String id = generate(Map.of("layerId", source.id(), "baseRevision", 2, "operation", "REPLACE",
                "rect", rect(5, 4, 3, 3), "replacementAssetId", asset));
        UUID candidateId = UUID.fromString(candidate(id).at("/assetIds/0").asString());
        assertThat(editor.get(owner, projectId).document()).isEqualTo(before);
        var preview = assets.readPixels(owner, candidateId);
        // 独立将每个原图像素中心正向映射到画布，不能直接使用旋转后的外接框。
        int inside = 0;
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 6; x++) {
                double dx = (x + 0.5) * 1.2, dy = (y + 0.5) * 0.9;
                double sx = 6 + (dx - dy) / Math.sqrt(2);
                double sy = 1 + (dx + dy) / Math.sqrt(2);
                boolean selected = sx >= 5 && sx < 8 && sy >= 4 && sy < 7;
                if (selected) inside++;
                assertThat(preview.getRGB(x, y)).as("旋转替换 (%d, %d)", x, y)
                        .isEqualTo(selected ? REPLACEMENT : original.getRGB(x, y));
            }
        }
        assertThat(inside).isEqualTo(8);
        body(client.post(runs + "/" + id + "/apply", Map.of("baseRevision", 2), null, true), 200);
        assertThat(editor.get(owner, projectId).document().layers())
                .containsExactly(rotated.withAsset(candidateId, rotated.x(), rotated.y()), other);
        assertHistory(3, "REGION_REPLACE", id);
    }

    @Test
    void discardedCandidateCannotBeAppliedAndDoesNotCreateAVersion() throws Exception {
        var before = editor.get(owner, projectId);
        String id = generate(erase(1));
        candidate(id);
        String endpoint = runs + "/" + id;
        body(client.post(endpoint + "/discard", Map.of(), null, true), 200);
        body(client.post(endpoint + "/apply", Map.of("baseRevision", 1), null, true), 409);
        assertThat(editor.get(owner, projectId)).isEqualTo(before);
        assertThat(body(client.get(path + "/versions"), 200).path("items").size()).isOne();
    }

    @Test
    void rejectsStaleCandidateEvenIfTheClientSubstitutesANewerRevision() throws Exception {
        String id = generate(erase(1));
        candidate(id);
        var renamed = editor.rename(owner, projectId, 1, "另一个窗口刚刚更名");
        for (int revision : List.of(1, 2)) {
            body(client.post(runs + "/" + id + "/apply", Map.of("baseRevision", revision), null, true), 409);
        }
        assertThat(body(client.post(runs, erase(1), null, true), 409).path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(editor.get(owner, projectId)).isEqualTo(renamed);
        assertThat(body(client.get(path + "/versions"), 200).path("items").size()).isOne();
    }

    @Test
    void protectsProjectBoundCandidatesAndForeignAssetsWithAuthenticationAndCsrf() throws Exception {
        var other = new EditorBrowser(port);
        assertThat(other.login("region-test", PASSWORD).statusCode()).isEqualTo(204);
        other.loadCsrf();
        assertThat(client.post(runs, erase(1), null, false).statusCode()).isEqualTo(403);
        body(other.post(runs, erase(1), null, true), 404);
        body(other.get(options()), 404);
        UUID foreign = assets.createProcessed("region-test", original).id();
        body(client.post(runs, Map.of("layerId", source.id(), "baseRevision", 1, "operation", "REPLACE",
                "rect", rect(2, 2, 2, 2), "replacementAssetId", foreign), null, true), 404);
        String id = generate(erase(1));
        var result = candidate(id);
        body(other.get("/runs/" + id), 404);
        body(other.get("/assets/" + result.at("/assetIds/0").asString() + "/content"), 404);
        var sibling = editor.create(owner, source.assetId(), "同素材另一件作品");
        for (String action : List.of("apply", "discard")) {
            String suffix = "/region-runs/" + id + "/" + action;
            var payload = action.equals("apply") ? Map.of("baseRevision", 1) : Map.of();
            assertThat(client.post(path + suffix, payload, null, false).statusCode()).isEqualTo(403);
            body(other.post(path + suffix, payload, null, true), 404);
            body(client.post("/projects/" + sibling.id() + suffix, payload, null, true), 404);
        }
        assertThat(editor.get(owner, sibling.id())).isEqualTo(sibling);
        assertThat(editor.get(owner, projectId).revision()).isOne();
        assertThat(body(client.get("/runs/" + id), 200)).isEqualTo(result);
    }

    @Test
    void cloudIsDisabledByDefaultEvenForASupportedProviderAndAnExplicitConfirmation() throws Exception {
        doReturn(true).when(provider).supportsRegion();
        var image = new BufferedImage(768, 768, BufferedImage.TYPE_INT_RGB);
        var project = editor.create(owner, assets.createProcessed(owner, image).id(), "云端默认关闭");
        UUID layer = project.document().layers().getFirst().id();
        String target = "/projects/" + project.id();
        var options = body(client.get(target + "/region-options?layerId=" + layer + "&baseRevision=1"), 200);
        assertThat(options.path("cloudEnabled").asBoolean(true)).isFalse();
        var request = Map.of("layerId", layer, "baseRevision", 1, "rect", rect(100, 200, 100, 150),
                "operation", "REPLACE", "cloud", true, "confirmed", true, "prompt", "换成橙子");
        body(client.post(target + "/region-runs", request, UUID.randomUUID().toString(), true), 403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run WHERE owner_id = ?", Integer.class, owner)).isZero();
        verify(provider, never()).submitRegion(any(), any(), any());
    }

    @Test
    void rejectsInvalidSelectionsAndUnavailableLayersBeforeEnqueue() throws Exception {
        for (var invalid : List.of(rect(-1, 0, 2, 2), rect(0, 0, 0, 2), rect(0, 5, 1, 2),
                rect(5, 0, Integer.MAX_VALUE, 1))) {
            body(client.post(runs, Map.of("layerId", source.id(), "baseRevision", 1,
                    "operation", "ERASE", "rect", invalid), null, true), 422);
        }
        body(client.post(runs, Map.of("layerId", source.id(), "baseRevision", 1,
                "operation", "REPLACE", "rect", rect(2, 2, 2, 2)), null, true), 422);
        long revision = 1;
        for (Layer disabled : List.of(source.withLock(true), source.withVisibility(false), source.withOpacity(0))) {
            var doc = new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, 6, 6, List.of(disabled));
            revision = editor.commit(owner, projectId, revision, doc).revision();
            assertThat(body(client.post(runs, erase(revision), null, true), 422).path("code").asString())
                    .isEqualTo(disabled.locked() ? "LAYER_LOCKED" : "LAYER_NOT_VISIBLE");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run WHERE owner_id = ?", Integer.class, owner)).isZero();
    }
}
