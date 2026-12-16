package com.yuli.yulight.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.tool.ToolRegistry;
import com.yuli.yulight.web.ApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class EditorPostgresTest {

    @TempDir(factory = BuildTempDir.class)
    static Path objectDirectory;

    private static final String SCHEMA = "editor_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OWNER = "editor-test-owner";
    private static final String OTHER = "editor-test-other";
    private static AnnotationConfigApplicationContext context;
    private static DriverManagerDataSource migrationDataSource;
    private static boolean migrated;

    @BeforeAll
    static void setUpDatabase() {
        String url = System.getenv("YULIGHT_EDITOR_TEST_JDBC");
        String username = System.getenv("YULIGHT_EDITOR_TEST_USERNAME");
        String password = System.getenv("YULIGHT_EDITOR_TEST_PASSWORD");
        migrationDataSource = new DriverManagerDataSource(url, username, password);
        Flyway.configure().dataSource(migrationDataSource).schemas(SCHEMA).defaultSchema(SCHEMA).load().migrate();
        migrated = true;

        var dataSource = new DriverManagerDataSource(url, username, password);
        dataSource.setSchema(SCHEMA);
        context = new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class, () -> dataSource);
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(AssetStorage.class, () -> new FileAssetStorage(objectDirectory.toString()));
        context.register(TransactionConfiguration.class, AssetService.class, EditorService.class, ToolRegistry.class);
        context.refresh();
    }

    @AfterAll
    static void removeTestSchema() {
        if (context != null) {
            context.close();
        }
        if (migrated) {
            new JdbcTemplate(migrationDataSource).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    @Test
    void aDifferentAccountCannotReadOrAttachAssets() throws Exception {
        var assets = context.getBean(AssetService.class);
        var projects = context.getBean(EditorService.class);
        var privateAsset = assets.create(OWNER, imageBytes());
        var publicToOther = assets.create(OTHER, imageBytes());
        var project = projects.create(OTHER, publicToOther.id(), null);

        assertEquals("ASSET_NOT_FOUND", assertThrows(ApiException.class, () -> assets.read(OTHER, privateAsset.id())).code());
        assertEquals("ASSET_NOT_FOUND", assertThrows(ApiException.class,
                () -> projects.addLayer(OTHER, project.id(), 1, privateAsset.id(), null)).code());
        assertEquals("PROJECT_NOT_FOUND", assertThrows(ApiException.class, () -> projects.get(OWNER, project.id())).code());
        assertEquals(1, projects.get(OTHER, project.id()).document().layers().size());
    }

    @Test
    void undoAndRedoAlwaysIncreaseTheRevisionAndNewWritesDropTheRedoPath() throws Exception {
        var assets = context.getBean(AssetService.class);
        var projects = context.getBean(EditorService.class);
        var asset = assets.create(OWNER, imageBytes());
        var initial = projects.create(OWNER, asset.id(), "历史测试");
        var edit = projects.addLayer(OWNER, initial.id(), 1, asset.id(), "第二层");
        var undo = projects.history(OWNER, initial.id(), 2, true);
        var redo = projects.history(OWNER, initial.id(), 3, false);

        assertEquals(2, edit.document().layers().size());
        assertEquals(3, undo.revision());
        assertTrue(undo.canRedo());
        assertEquals(initial.document(), undo.document());
        assertEquals(4, redo.revision());
        assertEquals(edit.document(), redo.document());
        assertFalse(redo.canRedo());

        projects.history(OWNER, initial.id(), 4, true);
        var branch = projects.addLayer(OWNER, initial.id(), 5, asset.id(), "新分支");
        assertEquals(6, branch.revision());
        assertEquals("新分支", branch.document().layers().getLast().name());
        assertFalse(branch.canRedo());
        assertEquals("NO_REDO", assertThrows(ApiException.class,
                () -> projects.history(OWNER, initial.id(), 6, false)).code());
    }

    @Test
    void concurrentWritesFromTheSameRevisionCommitExactlyOnce() throws Exception {
        var assets = context.getBean(AssetService.class);
        var projects = context.getBean(EditorService.class);
        var asset = assets.create(OWNER, imageBytes());
        var initial = projects.create(OWNER, asset.id(), "并发测试");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<String> writer = () -> {
            ready.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            try {
                projects.commit(OWNER, initial.id(), initial.revision(), initial.document());
                return "SUCCESS";
            } catch (ApiException exception) {
                return exception.code();
            }
        };

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(writer);
            var second = executor.submit(writer);
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }
            assertEquals(List.of("REVISION_CONFLICT", "SUCCESS"),
                    List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)).stream().sorted().toList());
        }
        assertEquals(2, projects.get(OWNER, initial.id()).revision());
    }

    @Test
    void readsLegacyLayerDefaultsAndPreservesThemAcrossSaveUndoAndRedo() throws Exception {
        var assets = context.getBean(AssetService.class);
        var editor = context.getBean(EditorService.class);
        var tools = context.getBean(ToolRegistry.class);
        var jdbc = context.getBean(JdbcTemplate.class);
        var asset = assets.create(OWNER, imageBytes());
        var initial = editor.create(OWNER, asset.id(), "旧版作品");
        assertEquals(2, initial.document().schemaVersion());
        UUID layerId = initial.document().layers().getFirst().id();
        // 显式写入升级前的 JSON，避免用新构造器模拟旧数据而错过反序列化问题。
        String legacy = """
                {"schemaVersion":1,"width":16,"height":12,"layers":[
                  {"id":"%s","assetId":"%s","name":"旧图层","x":2,"y":-1,"rotation":30,"visible":false}]}
                """.formatted(layerId, asset.id());
        jdbc.update("UPDATE project_version SET document = CAST(? AS jsonb) WHERE project_id = ?", legacy, initial.id());
        var old = editor.get(OWNER, initial.id());
        assertEquals(1, old.document().schemaVersion());
        var layer = old.document().layers().getFirst();
        assertEquals(1.0, layer.scaleX());
        assertEquals(1.0, layer.scaleY());
        assertEquals(1.0, layer.opacity());
        assertFalse(layer.locked());
        assertFalse(layer.visible());

        var edited = tools.execute(OWNER, old, layerId, "opacity", Map.of("opacity", 0));
        editor.commit(OWNER, initial.id(), 1, edited);
        var saved = editor.get(OWNER, initial.id()).document();
        assertEquals(2, saved.schemaVersion());
        assertEquals(edited.layers(), saved.layers());
        assertEquals(0.0, saved.layers().getFirst().opacity());
        assertEquals(old.document(), editor.history(OWNER, initial.id(), 2, true).document());
        assertEquals(saved, editor.history(OWNER, initial.id(), 3, false).document());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM project_version WHERE project_id = ?",
                Integer.class, initial.id()));
    }

    @Test
    void croppedLayerReceivesANewAssetAndKeepsTheOriginal() throws Exception {
        var assets = context.getBean(AssetService.class);
        var editor = context.getBean(EditorService.class);
        var tools = context.getBean(ToolRegistry.class);
        var asset = assets.create(OWNER, imageBytes());
        var project = editor.create(OWNER, asset.id(), null);
        var layer = project.document().layers().getFirst();

        var result = tools.execute(OWNER, project, layer.id(), "crop",
                Map.of("x", 2, "y", 3, "width", 10, "height", 5));
        var committed = editor.commit(OWNER, project.id(), 1, result);
        var updatedLayer = committed.document().layers().getFirst();
        var cropped = assets.get(OWNER, updatedLayer.assetId());

        assertEquals(layer.id(), updatedLayer.id());
        assertEquals(2, updatedLayer.x());
        assertEquals(3, updatedLayer.y());
        assertEquals(10, cropped.width());
        assertEquals(5, cropped.height());
        assertEquals(16, assets.get(OWNER, layer.assetId()).width());
        assertEquals(layer.assetId(), editor.history(OWNER, project.id(), 2, true).document().layers().getFirst().assetId());
    }

    @Test
    void rotatingTheInitialLayerKeepsItsCenterInsideTheCanvas() throws Exception {
        var assets = context.getBean(AssetService.class);
        var editor = context.getBean(EditorService.class);
        var tools = context.getBean(ToolRegistry.class);
        var asset = assets.create(OWNER, imageBytes());
        var project = editor.create(OWNER, asset.id(), null);
        var layer = project.document().layers().getFirst();

        var rotated = tools.execute(OWNER, project, layer.id(), "rotate", Map.of("degrees", 90)).layers().getFirst();

        assertEquals(90, rotated.rotation());
        assertEquals(14, rotated.x(), 0.0001);
        assertEquals(-2, rotated.y(), 0.0001);
    }

    private static byte[] imageBytes() throws Exception {
        var image = new BufferedImage(16, 12, BufferedImage.TYPE_INT_ARGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "PNG", output);
        return output.toByteArray();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TransactionConfiguration {
    }

    static class BuildTempDir implements TempDirFactory {

        @Override
        public Path createTempDirectory(AnnotatedElementContext annotation, ExtensionContext extension) throws Exception {
            var testOutput = Path.of(EditorPostgresTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.createTempDirectory(testOutput, "editor-assets-");
        }
    }
}
