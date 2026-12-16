package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.asset.AssetView;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.job.EditorWorkflowIntegrationTest.EditorBrowser;
import com.yuli.yulight.web.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"yulight.auth.username=cutout-test", "yulight.provider.type=mock",
                "yulight.storage.type=local",
                "yulight.jobs.enabled=false", "yulight.auth.registration-enabled=true"})
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class CutoutIntegrationTest {

    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String SCHEMA = "cutout_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final Path STORAGE = Path.of("../.build/workflow-assets").toAbsolutePath().normalize();
    private static final byte[] MASK = {(byte) 255, (byte) 129, (byte) 255, 0};
    private static final String COLOR = "&backgroundColor=%231234AB";

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("yulight.auth.password", () -> PASSWORD);
        properties.add("yulight.storage.local-root", STORAGE::toString);
        EditorWorkflowIntegrationTest.configureDatabase(properties, SCHEMA);
    }

    @LocalServerPort
    private int port;
    @MockitoSpyBean
    private AssetService assets;
    @Autowired
    private EditorService editor;
    @Autowired
    private JdbcTemplate jdbc;

    private final String owner = "Cutout" + UUID.randomUUID().toString().substring(0, 8);
    private EditorBrowser client;
    private UUID projectId;
    private String path;
    private Layer layer;

    @BeforeEach
    void createFixture() throws Exception {
        client = new EditorBrowser(port);
        client.loadCsrf();
        var account = Map.of("username", owner, "password", PASSWORD);
        assertThat(client.post("/auth/register", account, null, true).statusCode()).isEqualTo(201);
        assertThat(client.login(owner, PASSWORD).statusCode()).isEqualTo(204);
        client.loadCsrf();

        // 四个像素同时覆盖保留、半透明相乘、原素材透明和蒙版擦除。
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 2, 2, new int[] {0xff123456, 0x80a06040, 0x007799aa, 0xff983319}, 0, 2);
        var project = editor.create(owner, assets.createProcessed(owner, image).id(), "主体分离");
        projectId = project.id();
        path = "/projects/" + projectId;
        layer = project.document().layers().getFirst();
    }

    private String endpoint(long revision) {
        return path + "/cutouts?layerId=" + layer.id() + "&baseRevision=" + revision + "&width=2&height=2";
    }

    private void reject(String url, byte[] mask, int status, String code) throws Exception {
        assertThat(body(client.postBytes(url, mask, UUID.randomUUID().toString(), true), status)
                .path("code").asString()).isEqualTo(code);
    }

    private void assertCounts(int assetCount, int versionCount) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset WHERE owner_id = ?", Integer.class, owner))
                .isEqualTo(assetCount);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM project_version WHERE project_id = ?", Integer.class, projectId))
                .isEqualTo(versionCount);
    }

    @Test
    void acceptsTheMaskAndBackgroundOncePreservingOriginalPixelsTransformAndUndo() throws Exception {
        var source = layer.transformed(1.5, 0.25, 35, 1.2, 0.6).withOpacity(0.75);
        var top = layer.withIdentity(UUID.randomUUID(), "上方图层").withLock(true);
        var before = new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, 5, 3, List.of(source, top));
        editor.commit(owner, projectId, 1, before);
        String key = UUID.randomUUID().toString();
        String url = endpoint(2) + COLOR;
        var saved = body(client.postBytes(url, MASK, key, true), 200);
        assertThat(saved.path("revision").asLong()).isEqualTo(3);
        assertThat(saved.path("canUndo").asBoolean()).isTrue();
        assertThat(saved.path("canRedo").asBoolean()).isFalse();
        assertThat(body(client.postBytes(url, MASK, key, true), 200)).isEqualTo(saved);
        assertThat(body(client.postBytes(url, new byte[] {1, 2, 3, 4}, key, true), 409).path("code").asString())
                .isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(body(client.postBytes(endpoint(2), MASK, key, true), 409).path("code").asString())
                .isEqualTo("IDEMPOTENCY_KEY_REUSED");
        reject(url, MASK, 409, "REVISION_CONFLICT");
        assertCounts(3, 3);

        var after = editor.get(owner, projectId).document();
        var layers = after.layers();
        assertThat(layers).hasSize(4);
        var background = layers.get(1);
        var subject = layers.get(2);
        assertThat(layers).containsExactly(source.withVisibility(false), background, subject, top);
        assertThat(background).isEqualTo(new Layer(background.id(), background.assetId(), "纯色背景", 0, 0, 0, true));
        assertThat(subject).isEqualTo(source.withIdentity(subject.id(), "主体").withAsset(subject.assetId(), 1.5, 0.25));
        assertThat(subject.assetId()).isNotEqualTo(source.assetId());
        assertThat(assets.get(owner, subject.assetId()).contentType()).isEqualTo("image/png");
        var color = assets.readPixels(owner, background.assetId());
        assertThat(color.getWidth()).isEqualTo(5);
        assertThat(color.getHeight()).isEqualTo(3);
        assertThat(color.getRGB(4, 2)).isEqualTo(0xff1234ab);
        var pixels = assets.readPixels(owner, subject.assetId());
        assertThat(pixels.getWidth()).isEqualTo(2);
        assertThat(pixels.getHeight()).isEqualTo(2);
        assertThat(pixels.getRGB(0, 0)).isEqualTo(0xff123456);
        assertThat(pixels.getRGB(1, 0)).isEqualTo(0x41a06040);
        assertThat(pixels.getRGB(0, 1)).isEqualTo(0x007799aa);
        assertThat(pixels.getRGB(1, 1)).isEqualTo(0x00983319);
        assertThat(assets.readPixels(owner, source.assetId()).getRGB(1, 0)).isEqualTo(0x80a06040);
        var versions = body(client.get(path + "/versions"), 200);
        var entry = body(client.get(path + "/versions/" + versions.path("currentVersionId").asString()), 200);
        assertThat(entry.path("source").asString()).isEqualTo("CUTOUT");
        assertThat(editor.history(owner, projectId, 3, true).document()).isEqualTo(before);
        assertThat(editor.history(owner, projectId, 4, false).document()).isEqualTo(after);
        editor.delete(owner, projectId, 5);
        assertThat(body(client.postBytes(url, MASK, key, true), 404).path("code").asString()).isEqualTo("PROJECT_NOT_FOUND");
    }

    @Test
    void centerCropsAnOwnedImageIntoTheCanvasWithoutReplacingTheSource() throws Exception {
        var wide = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < wide.getHeight(); y++) {
            wide.setRGB(0, y, 4, 1, new int[] {0xff0000, 0x00ff00, 0x0000ff, 0xffffff}, 0, 4);
        }
        UUID asset = assets.createProcessed(owner, wide).id();
        var response = body(client.postBytes(endpoint(1) + "&backgroundAssetId=" + asset, MASK, null, true), 200);
        assertThat(response.at("/document/layers/1/name").asString()).isEqualTo("图片背景");
        var layers = editor.get(owner, projectId).document().layers();
        assertThat(layers).extracting(Layer::name).containsExactly("原始图片", "图片背景", "主体");
        var background = assets.readPixels(owner, layers.get(1).assetId());
        assertThat(background.getWidth()).isEqualTo(2);
        assertThat(background.getHeight()).isEqualTo(2);
        assertThat(background.getRGB(0, 0)).isEqualTo(0xff00ff00);
        assertThat(background.getRGB(1, 1)).isEqualTo(0xff0000ff);
        assertThat(assets.readPixels(owner, asset).getWidth()).isEqualTo(4);
        assertCounts(4, 2);
    }

    @Test
    void rejectsInvalidShapesEmptyResultsAndConflictingBackgroundsWithoutWriting() throws Exception {
        String url = endpoint(1);
        for (int length : List.of(0, 3, 5)) reject(url, new byte[length], 422, "INVALID_MASK");
        for (String shape : List.of("4&height=1", "0&height=2", "8193&height=1", "4001&height=4000")) {
            reject(url.replace("2&height=2", shape), MASK, 422, "INVALID_MASK");
        }
        reject(url + COLOR, new byte[4], 422, "EMPTY_SUBJECT");
        reject(url, new byte[] {0, 0, (byte) 255, 0}, 422, "EMPTY_SUBJECT");
        reject(url + "&backgroundColor=%23fff", MASK, 422, "INVALID_BACKGROUND");
        reject(url + COLOR + "&backgroundAssetId=" + layer.assetId(), MASK, 422, "INVALID_BACKGROUND");
        reject(url.replace(layer.id().toString(), UUID.randomUUID().toString()), MASK, 422, "LAYER_NOT_FOUND");
        assertCounts(1, 1);
        assertThat(editor.get(owner, projectId).revision()).isOne();
    }

    @Test
    void rollsBackBothFilesAndAllowsRetryWithTheSameKeyWhenSavingFails() throws Exception {
        List<Path> written = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            var asset = (AssetView) invocation.callRealMethod();
            var key = jdbc.queryForObject("SELECT object_key FROM asset WHERE id = ?", String.class, asset.id());
            written.add(STORAGE.resolve(key));
            if (written.size() == 2) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TEST_STORAGE_FAILURE", "模拟第二张素材写入后失败");
            }
            return asset;
        }).when(assets).createProcessed(eq(owner), any(BufferedImage.class));

        String key = UUID.randomUUID().toString();
        String url = endpoint(1) + COLOR;
        assertThat(body(client.postBytes(url, MASK, key, true), 503).path("code").asString())
                .isEqualTo("TEST_STORAGE_FAILURE");
        assertThat(written).hasSize(2).allSatisfy(file -> assertThat(file).doesNotExist());
        assertCounts(1, 1);
        assertThat(editor.get(owner, projectId).document().layers()).containsExactly(layer);
        assertThat(body(client.postBytes(url, MASK, key, true), 200).path("revision").asLong()).isEqualTo(2);
        assertCounts(3, 2);
    }

    @Test
    void preventsCrossAccountAccessAndEditConflictsBeforeSavingAnyAsset() throws Exception {
        String url = endpoint(1);
        assertThat(client.postBytes(url, MASK, null, false).statusCode()).isEqualTo(403);
        var other = new EditorBrowser(port);
        assertThat(other.login("cutout-test", PASSWORD).statusCode()).isEqualTo(204);
        other.loadCsrf();
        assertThat(body(other.postBytes(url, MASK, null, true), 404).path("code").asString())
                .isEqualTo("PROJECT_NOT_FOUND");
        var foreign = assets.createProcessed("cutout-test", new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB));
        reject(url + "&backgroundAssetId=" + foreign.id(), MASK, 404, "ASSET_NOT_FOUND");

        // 本测试关闭后台领取，确保写入前能稳定观察到排队中的编辑。
        var tool = Map.of("baseRevision", 1, "layerId", layer.id(), "toolId", "duplicate", "params", Map.of());
        body(client.post(path + "/tool-runs", tool, null, true), 202);
        reject(url, MASK, 409, "PROJECT_BUSY");
        assertCounts(1, 1);
        assertThat(editor.get(owner, projectId).document().layers()).containsExactly(layer);
    }

    @Test
    void checksLayerStateAndAvailableSlotsBeforeAcceptingATransparentSubject() throws Exception {
        long revision = 1;
        for (var disabled : List.of(layer.withLock(true), layer.withVisibility(false), layer.withOpacity(0))) {
            var document = new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, 2, 2, List.of(disabled));
            revision = editor.commit(owner, projectId, revision, document).revision();
            reject(endpoint(revision), MASK, 422, disabled.locked() ? "LAYER_LOCKED" : "LAYER_NOT_VISIBLE");
        }
        var layers = new ArrayList<>(List.of(layer));
        while (layers.size() < 31) layers.add(layer.withIdentity(UUID.randomUUID(), "图片"));
        var full = new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, 2, 2, layers);
        revision = editor.commit(owner, projectId, revision, full).revision();
        reject(endpoint(revision) + COLOR, MASK, 422, "LAYER_LIMIT_REACHED");
        assertCounts(1, 5);
        body(client.postBytes(endpoint(revision), MASK, null, true), 200);
        var result = editor.get(owner, projectId);
        assertThat(result.document().layers()).hasSize(32);
        var subject = result.document().layers().get(1);
        assertThat(subject.name()).isEqualTo("主体");
        String url = endpoint(result.revision()).replace(layer.id().toString(), subject.id().toString());
        reject(url, MASK, 422, "LAYER_LIMIT_REACHED");
        assertCounts(2, 6);
    }
}
