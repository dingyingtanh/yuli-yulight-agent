package com.yuli.yulight.job;

import com.yuli.yulight.agent.PlanStep;
import com.yuli.yulight.agent.Planner;
import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.provider.GenerationResult;
import com.yuli.yulight.provider.ImageProvider;
import com.yuli.yulight.provider.ProviderException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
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
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"yulight.auth.username=workflow-test", "yulight.provider.type=mock",
                "yulight.storage.type=local", "yulight.storage.local-root=../.build/workflow-assets",
                "yulight.jobs.enabled=true", "yulight.jobs.poll-delay-ms=75",
                "yulight.auth.registration-enabled=true"})
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class EditorWorkflowIntegrationTest {

    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String BOOTSTRAP_USERNAME = "workflow-test";
    private static final String SCHEMA = "workflow_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private JobStore jobs;
    @Autowired
    private EditorService editor;
    @Autowired
    private AssetService assets;
    @Autowired
    private RunService runs;
    @Autowired
    private TransactionTemplate transactions;
    @MockitoSpyBean
    private ImageProvider imageProvider;
    @MockitoSpyBean
    private Planner planner;

    private EditorBrowser browser;

    @DynamicPropertySource
    static void account(DynamicPropertyRegistry properties) {
        properties.add("yulight.auth.password", () -> PASSWORD);
        configureDatabase(properties, SCHEMA);
    }

    static void configureDatabase(DynamicPropertyRegistry properties, String schema) {
        // COS 地址优先于 storage.type。独立测试库生成的素材必须留在测试目录。
        properties.add("cos.client.host", () -> "");
        properties.add("spring.datasource.url", () -> {
            String base = System.getenv("YULIGHT_EDITOR_TEST_JDBC");
            return base + (base.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        });
        properties.add("spring.datasource.username", () -> System.getenv("YULIGHT_EDITOR_TEST_USERNAME"));
        properties.add("spring.datasource.password", () -> System.getenv("YULIGHT_EDITOR_TEST_PASSWORD"));
        properties.add("spring.flyway.default-schema", () -> schema);
        properties.add("spring.flyway.schemas", () -> schema);
    }

    @BeforeEach
    void openBrowser() {
        browser = new EditorBrowser(port);
    }

    @Test
    void registersAnAccountWithCsrf() throws Exception {
        assertThat(body(browser.get("/auth/options"), 200).get("registrationEnabled").booleanValue()).isTrue();
        var account = Map.of("username", "WorkflowMember", "password", UUID.randomUUID().toString());
        assertThat(browser.post("/auth/register", account, null, false).statusCode()).isEqualTo(403);
        browser.loadCsrf();
        assertThat(browser.post("/auth/register", account, null, true).statusCode()).isEqualTo(201);
    }

    @Test
    void rejectsInvalidDuplicateAndReservedUsernames() throws Exception {
        var password = UUID.randomUUID().toString();
        browser.loadCsrf();
        var invalid = Map.of("username", "invalid username", "password", password);
        assertThat(browser.post("/auth/register", invalid, null, true).statusCode()).isEqualTo(400);
        var shortPassword = Map.of("username", "InvalidPassword", "password", "abc");
        assertThat(browser.post("/auth/register", shortPassword, null, true).statusCode()).isEqualTo(400);
        var reserved = Map.of("username", "WORKFLOW-TEST", "password", password);
        assertThat(body(browser.post("/auth/register", reserved, null, true), 409).path("code").asString())
                .isEqualTo("USERNAME_UNAVAILABLE");
        var reservedEditor = Map.of("username", "EDITOR", "password", password);
        assertThat(body(browser.post("/auth/register", reservedEditor, null, true), 409).path("code").asString())
                .isEqualTo("USERNAME_UNAVAILABLE");

        var newAccount = Map.of("username", "UniqueMember", "password", password);
        assertThat(browser.post("/auth/register", newAccount, null, true).statusCode()).isEqualTo(201);
        var duplicate = Map.of("username", "UNIQUEmember", "password", UUID.randomUUID().toString());
        assertThat(body(browser.post("/auth/register", duplicate, null, true), 409).path("code").asString())
                .isEqualTo("USERNAME_UNAVAILABLE");
    }

    @Test
    void authenticatesRegisteredAccountsAndIsolatesProjects() throws Exception {
        String username = "ProjectMember";
        String password = UUID.randomUUID().toString();
        browser.loadCsrf();
        assertThat(browser.post("/auth/register", Map.of("username", username, "password", password), null, true)
                .statusCode()).isEqualTo(201);
        assertThat(browser.get("/auth/session").statusCode()).isEqualTo(401);

        var account = jobs.database().queryForMap("""
                SELECT username, login_key, password_hash, created_at FROM editor_account WHERE login_key = ?
                """, "projectmember");
        assertThat(account).containsEntry("username", username).containsEntry("login_key", "projectmember");
        assertThat(account.get("created_at")).isNotNull();
        String hash = (String) account.get("password_hash");
        assertThat(hash).startsWith("{bcrypt}");
        assertThat(new BCryptPasswordEncoder().matches(password, hash.substring("{bcrypt}".length()))).isTrue();

        var member = new EditorBrowser(port);
        assertThat(body(member.login("projectmember", UUID.randomUUID().toString()), 401).path("code").asString())
                .isEqualTo("INVALID_CREDENTIALS");
        assertThat(member.login("PROJECTMEMBER", password).statusCode()).isEqualTo(204);
        assertThat(body(member.get("/auth/session"), 200).path("username").asString()).isEqualTo(username);
        assertThat(browser.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);

        String memberProject = createProject(member, "新账号项目");
        String bootstrapProject = createProject(browser, "旧账号项目");
        assertThat(member.get("/projects/" + bootstrapProject).statusCode()).isEqualTo(404);
        assertThat(member.delete("/projects/" + bootstrapProject + "?baseRevision=1", true).statusCode()).isEqualTo(404);
        assertThat(browser.get("/projects/" + memberProject).statusCode()).isEqualTo(404);
        assertThat(body(member.get("/projects"), 200).valueStream().map(project -> project.path("id").asString()))
                .containsExactly(memberProject);
        assertThat(body(browser.get("/projects"), 200).valueStream().map(project -> project.path("id").asString()))
                .contains(bootstrapProject).doesNotContain(memberProject);

        assertThat(member.post("/auth/logout", Map.of(), null, true).statusCode()).isEqualTo(204);
        assertThat(member.get("/auth/session").statusCode()).isEqualTo(401);
        assertThat(browser.get("/auth/session").statusCode()).isEqualTo(200);
    }

    @Test
    void findsTheOldestProjectBeyondOneHundredAndPagesTiedTimestampsWithoutGaps() throws Exception {
        String owner = "ProjectSearchMember";
        String page = "/projects/page";
        assertThat(browser.get(page).statusCode()).isEqualTo(401);
        registerAndLogin(owner);
        UUID oldest = UUID.fromString(createProject(browser, "原稿 Promo%_ 海报"));
        UUID asset = editor.get(owner, oldest).document().layers().getFirst().assetId();
        List<String> ids = new ArrayList<>();
        // 共享素材，单个事务内的 100 条新作品具有完全相同的更新时间。
        transactions.executeWithoutResult(tx -> {
            jobs.database().update("UPDATE project SET updated_at = now() - interval '1 day' WHERE id = ?", oldest);
            for (int i = 0; i < 100; i++) {
                ids.add(editor.create(owner, asset, "PromoXY 海报 " + i).id().toString());
            }
        });
        ids.sort(String::compareTo);
        assertThat(body(browser.get("/projects"), 200).size()).isEqualTo(100);
        assertThat(body(browser.get(page), 200).path("items").size()).isEqualTo(20);
        var first = body(browser.get(page + "?limit=50"), 200);
        String cursor = URLEncoder.encode(first.path("nextCursor").asString(), StandardCharsets.UTF_8);
        assertThat(first.path("items").valueStream().map(item -> item.path("id").asString()))
                .containsExactlyElementsOf(ids.subList(0, 50));
        // 上一页末项的排序时间改变后，游标仍应使用翻页时保存的原始边界。
        body(browser.post("/projects/" + ids.get(49) + "/rename", Map.of("title", "第一页末项", "baseRevision", 1),
                null, true), 200);
        var second = body(browser.get(page + "?limit=50&before=" + cursor), 200);
        assertThat(second.path("items").valueStream().map(item -> item.path("id").asString()))
                .containsExactlyElementsOf(ids.subList(50, 100));
        String end = URLEncoder.encode(second.path("nextCursor").asString(), StandardCharsets.UTF_8);
        assertThat(browser.delete("/projects/" + ids.get(99) + "?baseRevision=1", true).statusCode()).isEqualTo(204);
        var last = body(browser.get(page + "?limit=50&before=" + end), 200);
        assertThat(last.path("items").valueStream().map(item -> item.path("id").asString()))
                .containsExactly(oldest.toString());
        assertThat(last.path("nextCursor").asString(null)).isNull();

        String search = page + "?query=" + URLEncoder.encode("pRoMo%_", StandardCharsets.UTF_8);
        assertThat(body(browser.get(search), 200).path("items")).isEqualTo(last.path("items"));
        assertThat(body(browser.get(search + "&before=" + cursor), 400).path("code").asString()).isEqualTo("INVALID_CURSOR");
        assertThat(body(browser.get(page + "?limit=51"), 400).path("code").asString()).isEqualTo("INVALID_LIMIT");
        var other = new EditorBrowser(port);
        assertThat(other.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        assertThat(body(other.get(search), 200).path("items").isEmpty()).isTrue();
        assertThat(body(other.get(page + "?before=" + cursor), 400).path("code").asString()).isEqualTo("INVALID_CURSOR");
        assertThat(browser.delete("/projects/" + oldest + "?baseRevision=1", true).statusCode()).isEqualTo(204);
        assertThat(body(browser.get(search), 200).path("items").isEmpty()).isTrue();
    }

    @Test
    void renamesOnlyTheOwnersIdleProjectOnceAndPreservesTheRedoBranch() throws Exception {
        String owner = "RenameMember";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "旧标题"));
        String path = "/projects/" + id;
        String rename = path + "/rename";
        var original = body(browser.get(path), 200);
        var added = body(browser.post(path + "/layers", Map.of("baseRevision", 1,
                "assetId", original.at("/document/layers/0/assetId").asString()), null, true), 200);
        body(browser.post(path + "/history-actions", Map.of("action", "UNDO", "baseRevision", 2), null, true), 200);
        var request = Map.of("baseRevision", 3, "title", "  新标题  ");
        assertThat(browser.post(rename, request, null, false).statusCode()).isEqualTo(403);
        var other = new EditorBrowser(port);
        assertThat(other.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        other.loadCsrf();
        assertThat(body(other.post(rename, request, null, true), 404).path("code").asString())
                .isEqualTo("PROJECT_NOT_FOUND");
        String layerId = original.at("/document/layers/0/id").asString();
        for (String tool : List.of("rename", "duplicate", "remove")) {
            var params = tool.equals("rename") ? Map.of("name", "新名称") : Map.of();
            var step = Map.of("baseRevision", 3, "layerId", layerId, "toolId", tool, "params", params);
            assertThat(body(other.post(path + "/tool-runs", step, null, true), 404).path("code").asString())
                    .isEqualTo("PROJECT_NOT_FOUND");
        }
        for (String title : List.of("  ", "图".repeat(121))) {
            assertThat(body(browser.post(rename, Map.of("baseRevision", 3, "title", title), null, true), 422)
                    .path("code").asString()).isEqualTo("INVALID_TITLE");
        }
        UUID busy = deferredRun(owner, id, "QUEUED", 1);
        assertThat(body(browser.post(rename, request, null, true), 409).path("code").asString()).isEqualTo("PROJECT_BUSY");
        runs.cancel(owner, busy);

        String key = UUID.randomUUID().toString();
        var renamed = body(browser.post(rename, request, key, true), 200);
        assertThat(renamed.path("revision").asLong()).isEqualTo(4);
        assertThat(renamed.path("title").asString()).isEqualTo("新标题");
        assertThat(renamed.path("document")).isEqualTo(original.path("document"));
        assertThat(renamed.path("canRedo").asBoolean()).isTrue();
        assertThat(renamed.path("canUndo").asBoolean()).isFalse();
        assertThat(body(browser.post(rename, request, key, true), 200)).isEqualTo(renamed);
        assertThat(body(browser.post(rename, request, null, true), 409).path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(body(browser.post(rename, Map.of("baseRevision", 4, "title", "新标题"), null, true), 200))
                .isEqualTo(renamed);
        var redone = body(browser.post(path + "/history-actions", Map.of("action", "REDO", "baseRevision", 4),
                null, true), 200);
        assertThat(redone.path("document")).isEqualTo(added.path("document"));
        assertThat(redone.path("title").asString()).isEqualTo("新标题");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM project_version WHERE project_id = ?",
                Long.class, id)).isEqualTo(2);
    }

    @Test
    void restoresByAppendingOneSnapshotAndKeepsAbandonedBranchesReachable() throws Exception {
        registerAndLogin("VersionRestore");
        String path = "/projects/" + createProject(browser, "两次编辑");
        String versions = path + "/versions";
        var original = body(browser.get(versions), 200).at("/items/0");
        assertThat(original.path("source").asString()).isEqualTo("CREATE");
        var added = body(browser.post(path + "/layers", Map.of("baseRevision", 1,
                "assetId", original.at("/document/layers/0/assetId").asString()), null, true), 200);
        String addedId = body(browser.get(versions), 200).path("currentVersionId").asString();
        var edited = applyTool(path, 2, added.at("/document/layers/1/id").asString(), "move", Map.of("x", 8, "y", 9));
        var page = body(browser.get(versions), 200);
        assertThat(page.path("revision").asLong()).isEqualTo(3);
        assertThat(page.path("items").valueStream().map(item -> item.path("source").asString()))
                .containsExactlyInAnyOrder("MANUAL", "ADD_LAYER", "CREATE");
        assertThat(page.path("items").valueStream().map(item -> OffsetDateTime.parse(item.path("createdAt").asString())))
                .isSortedAccordingTo(Comparator.reverseOrder());
        var current = body(browser.get(versions + "/" + page.path("currentVersionId").asString()), 200);
        assertThat(current.path("toolId").asString()).isEqualTo("move");
        assertThat(page.path("items").valueStream()).contains(current, original);

        String restore = versions + "/" + original.path("id").asString() + "/restore";
        String key = UUID.randomUUID().toString();
        var request = Map.of("baseRevision", 3);
        var saved = body(browser.post(restore, request, key, true), 200);
        assertThat(saved.path("revision").asLong()).isEqualTo(4);
        assertThat(saved.path("document")).isEqualTo(original.path("document"));
        assertThat(body(browser.post(restore, request, key, true), 200)).isEqualTo(saved);
        var updated = body(browser.get(versions), 200);
        assertThat(updated.path("items").size()).isEqualTo(4);
        String appended = updated.path("currentVersionId").asString();
        assertThat(appended).isNotEqualTo(original.path("id").asString());
        assertThat(body(browser.get(versions + "/" + appended), 200).path("source").asString()).isEqualTo("RESTORE");

        String actions = path + "/history-actions";
        var undo = body(browser.post(actions, Map.of("action", "UNDO", "baseRevision", 4), null, true), 200);
        assertThat(undo.path("document")).isEqualTo(edited.path("document"));
        assertThat(body(browser.get(versions), 200).path("currentVersionId")).isEqualTo(page.path("currentVersionId"));
        var redo = body(browser.post(actions, Map.of("action", "REDO", "baseRevision", 5), null, true), 200);
        assertThat(redo.path("document")).isEqualTo(saved.path("document"));
        body(browser.post(actions, Map.of("action", "UNDO", "baseRevision", 6), null, true), 200);
        String branch = versions + "/" + addedId + "/restore";
        var branched = body(browser.post(branch, Map.of("baseRevision", 7), null, true), 200);
        assertThat(branched.path("document")).isEqualTo(added.path("document"));
        assertThat(branched.path("canRedo").asBoolean()).isFalse();
        assertThat(body(browser.get(versions), 200).path("items").valueStream().map(item -> item.path("id").asString()))
                .hasSize(5).contains(appended);
    }

    @Test
    void copiesLegacySnapshotsOnceWithoutEditingTheSourceOrDuplicatingAssets() throws Exception {
        String owner = "VersionCopy";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "旧版原作"));
        String path = "/projects/" + id;
        // 模拟旧库中无操作来源、无变换字段的快照，避免新构造器填上默认值。
        jobs.database().update("""
                UPDATE project_version SET source = NULL, document = jsonb_set(document, '{schemaVersion}', '1')
                    #- '{layers,0,scaleX}' #- '{layers,0,scaleY}' #- '{layers,0,opacity}' #- '{layers,0,locked}'
                WHERE project_id = ?
                """, id);
        var legacy = body(browser.get(path + "/versions"), 200).at("/items/0");
        String version = path + "/versions/" + legacy.path("id").asString();
        assertThat(legacy.path("source").asString(null)).isNull();
        assertThat(legacy.path("createdAt").asString()).isNotBlank();
        assertThat(legacy.at("/document/schemaVersion").asInt()).isEqualTo(1);
        assertThat(legacy.at("/document/layers/0/scaleX").asDouble()).isEqualTo(1);
        assertThat(legacy.at("/document/layers/0/opacity").asDouble()).isEqualTo(1);
        String asset = legacy.at("/document/layers/0/assetId").asString();
        var edited = body(browser.post(path + "/layers", Map.of("baseRevision", 1, "assetId", asset), null, true), 200);

        String key = UUID.randomUUID().toString();
        var request = Map.of("baseRevision", 2, "title", "  独立副本  ");
        var response = browser.post(version + "/copy", request, key, true);
        var copy = body(response, 201);
        String target = "/projects/" + copy.path("id").asString();
        assertThat(response.headers().firstValue("Location")).contains("/api/v1" + target);
        assertThat(body(browser.post(version + "/copy", request, key, true), 201)).isEqualTo(copy);
        assertThat(body(browser.post(version + "/copy", Map.of("baseRevision", 2, "title", "其他"), key, true), 409)
                .path("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(copy.path("title").asString()).isEqualTo("独立副本");
        assertThat(copy.path("revision").asLong()).isOne();
        assertThat(copy.path("canUndo").asBoolean()).isFalse();
        assertThat(copy.path("canRedo").asBoolean()).isFalse();
        assertThat(copy.at("/document/schemaVersion").asInt()).isEqualTo(CanvasDocument.CURRENT_SCHEMA);
        assertThat(copy.at("/document/layers")).isEqualTo(legacy.at("/document/layers"));
        assertThat(body(browser.get(target + "/versions"), 200).at("/items/0/source").asString()).isEqualTo("COPY");
        assertThat(body(browser.get(path), 200)).isEqualTo(edited);
        assertThat(body(browser.get("/projects"), 200).size()).isEqualTo(2);
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM asset WHERE owner_id = ?", Long.class, owner)).isOne();

        String restoreKey = UUID.randomUUID().toString();
        var restore = Map.of("baseRevision", 2);
        var restored = body(browser.post(version + "/restore", restore, restoreKey, true), 200);
        assertThat(restored.path("document")).isEqualTo(copy.path("document"));
        assertThat(body(browser.get(version), 200)).isEqualTo(legacy);
        assertThat(browser.delete(path + "?baseRevision=3", true).statusCode()).isEqualTo(204);
        assertThat(browser.post(version + "/copy", request, key, true).statusCode()).isEqualTo(404);
        assertThat(browser.post(version + "/restore", restore, restoreKey, true).statusCode()).isEqualTo(404);
        assertThat(body(browser.get(target), 200)).isEqualTo(copy);
        assertThat(browser.get("/assets/" + asset + "/content").statusCode()).isEqualTo(200);
    }

    @Test
    void rejectsForeignDeletedStaleOrBusyVersionsBeforeWriting() throws Exception {
        String owner = "VersionBoundary";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "权限与冲突"));
        String path = "/projects/" + id;
        String versions = path + "/versions";
        var initial = body(browser.get(versions), 200).at("/items/0");
        String initialId = initial.path("id").asString();
        String old = versions + "/" + initialId;
        UUID asset = UUID.fromString(initial.at("/document/layers/0/assetId").asString());
        UUID sibling = editor.create(owner, asset, "另一张作品").id();
        editor.addLayer(owner, id, 1, asset, "第二层");
        var page = body(browser.get(versions), 200);
        String current = versions + "/" + page.path("currentVersionId").asString();
        var other = new EditorBrowser(port);
        assertThat(other.get(versions).statusCode()).isEqualTo(401);
        assertThat(other.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        other.loadCsrf();
        assertThat(other.get(versions).statusCode()).isEqualTo(404);
        assertVersionInaccessible(other, old, 2);
        assertVersionInaccessible(browser, "/projects/" + sibling + "/versions/" + initialId, 1);

        for (String action : List.of("/copy", "/restore")) {
            var request = action.equals("/copy") ? Map.of("title", "冲突副本", "baseRevision", 1) : Map.of("baseRevision", 1);
            assertThat(browser.post(old + action, request, null, false).statusCode()).isEqualTo(403);
            assertThat(body(browser.post(old + action, request, null, true), 409).path("code").asString())
                    .isEqualTo("REVISION_CONFLICT");
        }
        for (String title : List.of("  ", "图".repeat(121), "控制\n字符")) {
            var request = Map.of("baseRevision", 2, "title", title);
            assertThat(body(browser.post(old + "/copy", request, null, true), 422).path("code").asString())
                    .isEqualTo("INVALID_TITLE");
        }
        var restore = Map.of("baseRevision", 2);
        assertThat(body(browser.post(current + "/restore", restore, null, true), 409).path("code").asString())
                .isEqualTo("VERSION_CURRENT");
        UUID busy = deferredRun(owner, id, "QUEUED", 1);
        assertThat(body(browser.post(old + "/restore", restore, null, true), 409).path("code").asString())
                .isEqualTo("PROJECT_BUSY");
        runs.cancel(owner, busy);
        assertThat(body(browser.get(versions), 200)).isEqualTo(page);
        assertThat(browser.delete(path + "?baseRevision=2", true).statusCode()).isEqualTo(204);
        assertThat(browser.get(versions).statusCode()).isEqualTo(404);
        assertVersionInaccessible(browser, old, 3);
        assertThat(body(browser.get("/projects"), 200).valueStream().map(project -> project.path("id").asString()))
                .containsExactly(sibling.toString());
    }

    private void assertVersionInaccessible(EditorBrowser client, String version, long revision) throws Exception {
        assertThat(client.get(version).statusCode()).isEqualTo(404);
        assertThat(client.post(version + "/restore", Map.of("baseRevision", revision), null, true).statusCode()).isEqualTo(404);
        var request = Map.of("baseRevision", revision, "title", "他人作品");
        assertThat(client.post(version + "/copy", request, null, true).statusCode()).isEqualTo(404);
    }

    @Test
    void tracesEveryAgentStepToTheSamePreTaskVersionEvenAcrossPages() throws Exception {
        registerAndLogin("VersionAgent");
        String path = "/projects/" + createProject(browser, "回到这次任务之前");
        String versions = path + "/versions";
        String layer = body(browser.get(path), 200).at("/document/layers/0/id").asString();
        var before = applyTool(path, 1, layer, "move", Map.of("x", 20, "y", 10));
        var base = body(browser.get(versions), 200).path("currentVersionId");
        var request = Map.of("baseRevision", 2, "instruction", "把当前图层重命名为封面，再复制当前图层");
        var plan = body(browser.post(path + "/plans", request, null, true), 201);
        String confirm = "/plans/" + plan.path("id").asString() + "/confirmations";
        String run = body(browser.post(confirm, Map.of(), null, true), 202).path("runId").asString();
        waitForSuccess(browser, run);
        var page = body(browser.get(versions + "?limit=1"), 200);
        String cursor = URLEncoder.encode(page.path("nextCursor").asString(), StandardCharsets.UTF_8);
        var second = body(browser.get(versions + "?limit=1&before=" + cursor), 200);
        var lastStep = page.at("/items/0");
        var firstStep = second.at("/items/0");
        assertThat(lastStep.path("stepNumber").asInt()).isEqualTo(2);
        assertThat(lastStep.path("toolId").asString()).isEqualTo("duplicate");
        assertThat(firstStep.path("stepNumber").asInt()).isOne();
        assertThat(firstStep.path("toolId").asString()).isEqualTo("rename");
        for (var step : List.of(lastStep, firstStep)) {
            assertThat(step.path("source").asString()).isEqualTo("AGENT");
            assertThat(step.path("runId").asString()).isEqualTo(run);
            assertThat(step.path("taskBaseVersionId")).isEqualTo(base);
            assertThat(body(browser.get(versions + "/" + step.path("id").asString()), 200)).isEqualTo(step);
        }
        String target = versions + "/" + lastStep.path("taskBaseVersionId").asString();
        assertThat(body(browser.get(target), 200).path("document")).isEqualTo(before.path("document"));
        var restored = body(browser.post(target + "/restore", Map.of("baseRevision", 4), null, true), 200);
        assertThat(restored.path("document")).isEqualTo(before.path("document"));
    }

    @Test
    void pagesEqualTimestampsByIdAndRejectsCursorsFromAnotherProject() throws Exception {
        String owner = "VersionPaging";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "版本分页"));
        String versions = "/projects/" + id + "/versions";
        UUID asset = editor.get(owner, id).document().layers().getFirst().assetId();
        UUID sibling = editor.create(owner, asset, "另一张作品").id();
        for (int i = 1; i <= 3; i++) {
            editor.addLayer(owner, id, i, asset, "图层 " + i);
        }
        jobs.database().update("UPDATE project_version SET created_at = now() - interval '1 day' WHERE project_id = ?", id);
        var ids = jobs.database().queryForList("SELECT id FROM project_version WHERE project_id = ? ORDER BY id DESC",
                String.class, id);
        var first = body(browser.get(versions + "?limit=2"), 200);
        assertThat(first.path("items").valueStream().map(item -> item.path("id").asString()))
                .containsExactlyElementsOf(ids.subList(0, 2));
        String cursor = URLEncoder.encode(first.path("nextCursor").asString(), StandardCharsets.UTF_8);
        editor.addLayer(owner, id, 4, asset, "翻页时写入");
        var second = body(browser.get(versions + "?limit=2&before=" + cursor), 200);
        assertThat(second.path("revision").asLong()).isEqualTo(5);
        assertThat(second.path("items").valueStream().map(item -> item.path("id").asString()))
                .containsExactlyElementsOf(ids.subList(2, 4));
        assertThat(second.path("nextCursor").asString(null)).isNull();
        assertThat(body(browser.get("/projects/" + sibling + "/versions?before=" + cursor), 400).path("code").asString())
                .isEqualTo("INVALID_CURSOR");
        assertThat(body(browser.get(versions + "?before=invalid"), 400).path("code").asString()).isEqualTo("INVALID_CURSOR");
        for (int limit : List.of(0, 51)) {
            assertThat(body(browser.get(versions + "?limit=" + limit), 400).path("code").asString()).isEqualTo("INVALID_LIMIT");
        }
    }

    @Test
    void duplicatesNextToTheSourceAndKeepsEachLayerIndependentAcrossUndo() throws Exception {
        registerAndLogin("LayerMember");
        String path = "/projects/" + createProject(browser, "图层操作");
        var original = body(browser.get(path), 200).at("/document/layers/0");
        String source = original.path("id").asString();
        var added = body(browser.post(path + "/layers", Map.of("baseRevision", 1, "name", "顶层",
                "assetId", original.path("assetId").asString()), null, true), 200);
        var copy = applyTool(path, 2, source, "duplicate", Map.of());
        var duplicate = copy.at("/document/layers/1");
        String copyId = duplicate.path("id").asString();
        assertThat(copyId).isNotBlank().isNotEqualTo(source);
        assertThat(duplicate.path("assetId")).isEqualTo(original.path("assetId"));
        assertThat(copy.at("/document/layers/0")).isEqualTo(original);
        assertThat(copy.at("/document/layers/2")).isEqualTo(added.at("/document/layers/1"));

        var moved = applyTool(path, 3, copyId, "move", Map.of("x", 13, "y", 7));
        assertThat(moved.at("/document/layers/1/x").asDouble()).isEqualTo(13);
        assertThat(moved.at("/document/layers/0")).isEqualTo(original);
        var renamed = applyTool(path, 4, copyId, "rename", Map.of("name", "  主体  "));
        assertThat(renamed.at("/document/layers/1/name").asString()).isEqualTo("主体");
        assertThat(renamed.at("/document/layers/1/id").asString()).isEqualTo(copyId);
        assertThat(applyTool(path, 5, copyId, "remove", Map.of()).path("document")).isEqualTo(added.path("document"));
        var restored = body(browser.post(path + "/history-actions", Map.of("action", "UNDO", "baseRevision", 6),
                null, true), 200);
        assertThat(restored.path("document")).isEqualTo(renamed.path("document"));
        assertThat(browser.get("/assets/" + original.path("assetId").asString() + "/content").statusCode()).isEqualTo(200);
    }

    @Test
    void rejectsInvalidLayerToolsBeforeEnqueuingOrSavingPlans() throws Exception {
        String owner = "LayerLimitsMember";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "图层边界"));
        String path = "/projects/" + id;
        var canvas = editor.get(owner, id).document();
        var layer = canvas.layers().getFirst();
        for (Object invalid : List.of("   ", "图".repeat(121), "底\n图", 42)) {
            rejectTool(path, 1, layer.id(), "rename", Map.of("name", invalid), "INVALID_TOOL_PARAMETERS");
        }
        rejectTool(path, 1, layer.id(), "remove", Map.of(), "LAST_LAYER");
        rejectTool(path, 1, UUID.randomUUID(), "duplicate", Map.of(), "LAYER_NOT_FOUND");
        for (String tool : List.of("duplicate", "remove")) {
            rejectTool(path, 1, layer.id(), tool, Map.of("extra", true), "INVALID_TOOL_PARAMETERS");
        }
        var full = new ArrayList<>(canvas.layers());
        while (full.size() < 32) {
            full.add(new Layer(UUID.randomUUID(), layer.assetId(), "素材 " + full.size(), 0, 0, 0, true));
        }
        editor.commit(owner, id, 1, new CanvasDocument(canvas.schemaVersion(), canvas.width(), canvas.height(), full));
        rejectTool(path, 2, layer.id(), "duplicate", Map.of(), "LAYER_LIMIT_REACHED");
        var duplicate = Map.of("baseRevision", 2, "instruction", "复制当前图层");
        assertThat(body(browser.post(path + "/plans", duplicate, null, true), 422).path("code").asString())
                .isEqualTo("LAYER_LIMIT_REACHED");
        var invalidPlan = Map.of("baseRevision", 2, "instruction", "移除当前图层，再复制当前图层");
        assertThat(body(browser.post(path + "/plans", invalidPlan, null, true), 422).path("code").asString())
                .isEqualTo("INVALID_PLAN");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM run WHERE project_id = ?", Long.class, id)).isZero();
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM edit_plan WHERE project_id = ?", Long.class, id)).isZero();
        assertThat(getRevision(path)).isEqualTo(2);
    }

    @Test
    void agentAppliesLayerToolsOnlyAfterConfirmationAndCanUndoJustTheCopy() throws Exception {
        registerAndLogin("LayerPlanMember");
        String path = "/projects/" + createProject(browser, "图层计划");
        var request = Map.of("baseRevision", 1, "instruction", "把当前图层重命名为封面，再复制当前图层");
        var draft = body(browser.post(path + "/plans", request, null, true), 201);
        assertThat(draft.path("steps").valueStream().map(step -> step.path("toolId").asString()))
                .containsExactly("rename", "duplicate");
        assertThat(draft.at("/steps/0/params/name").asString()).isEqualTo("封面");
        assertThat(getRevision(path)).isEqualTo(1);
        String confirm = "/plans/" + draft.path("id").asString() + "/confirmations";
        String run = body(browser.post(confirm, Map.of(), null, true), 202).path("runId").asString();
        assertThat(waitForSuccess(browser, run).path("completedSteps").asInt()).isEqualTo(2);
        assertThat(body(browser.get(path), 200).at("/document/layers").size()).isEqualTo(2);
        var undo = body(browser.post(path + "/history-actions", Map.of("action", "UNDO", "baseRevision", 3),
                null, true), 200);
        assertThat(undo.at("/document/layers").size()).isEqualTo(1);
        assertThat(undo.at("/document/layers/0/name").asString()).isEqualTo("封面");
    }

    @Test
    void revisedDraftLeavesTheOriginalIntactAndOnlyExecutesEditedValuesAfterConfirmation() throws Exception {
        String owner = "RevisePlanMember";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "调整编辑计划"));
        String path = "/projects/" + id;
        var before = editor.get(owner, id);
        var source = before.document().layers().getFirst();
        var original = body(browser.post(path + "/plans", Map.of("baseRevision", 1,
                "instruction", "从右侧裁掉 10%，再旋转 90 度，再调亮 15%"), null, true), 201);
        assertThat(original.at("/steps/2/params/brightness").asInt()).isEqualTo(15);
        String originalPath = "/plans/" + original.path("id").asString();
        var request = Map.of("baseRevision", 1, "changes", List.of(
                Map.of("stepId", "step-3", "params", Map.of("brightness", 8)),
                Map.of("stepId", "step-1", "params", Map.of("x", 4, "y", 8, "width", 560, "height", 340)),
                Map.of("stepId", "step-2", "params", Map.of("degrees", -90))));
        String key = UUID.randomUUID().toString();
        var response = browser.post(originalPath + "/drafts", request, key, true);
        var revised = body(response, 201);
        String revisedPath = "/plans/" + revised.path("id").asString();
        assertThat(revisedPath).isNotEqualTo(originalPath);
        assertThat(response.headers().firstValue("Location")).contains("/api/v1" + revisedPath);
        assertThat(body(browser.post(originalPath + "/drafts", request, key, true), 201)).isEqualTo(revised);
        assertThat(body(browser.get(originalPath), 200)).isEqualTo(original);
        assertThat(body(browser.get(revisedPath), 200)).isEqualTo(revised);
        assertThat(revised.path("status").asString()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(revised.path("baseRevision").asLong()).isEqualTo(1);
        for (int i = 0; i < 3; i++) {
            for (String field : List.of("id", "toolId", "layerId", "dependsOn")) {
                assertThat(revised.path("steps").get(i).path(field)).isEqualTo(original.path("steps").get(i).path(field));
            }
        }
        assertThat(revised.at("/steps/2/params")).isEqualTo(JSON.valueToTree(Map.of("brightness", 8)));
        verify(planner).plan(any(), any(), any());
        assertThat(editor.get(owner, id)).isEqualTo(before);
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM asset WHERE owner_id = ?", Long.class, owner)).isOne();
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM project_version WHERE project_id = ?",
                Long.class, id)).isOne();
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM run WHERE project_id = ?", Long.class, id)).isZero();

        String confirm = revisedPath + "/confirmations";
        String run = body(browser.post(confirm, Map.of(), null, true), 202).path("runId").asString();
        assertThat(waitForSuccess(browser, run).path("completedSteps").asInt()).isEqualTo(3);
        assertThat(body(browser.post(confirm, Map.of(), null, true), 202).path("runId").asString()).isEqualTo(run);
        assertThat(body(browser.post(revisedPath + "/drafts", request, null, true), 409).path("code").asString())
                .isEqualTo("PLAN_ALREADY_CONFIRMED");
        assertThat(body(browser.get(originalPath), 200)).isEqualTo(original);
        var result = editor.get(owner, id).document().layers().getFirst();
        assertThat(result.rotation()).isEqualTo(-90);
        var pixels = assets.readPixels(owner, result.assetId());
        assertThat(pixels.getWidth()).isEqualTo(560);
        assertThat(pixels.getHeight()).isEqualTo(340);
        // 左上角为暗色天空，调亮 8% 后蓝色通道增加 round(255 × 0.08) = 20。
        int blue = assets.readPixels(owner, source.assetId()).getRGB(4, 8) & 255;
        assertThat(pixels.getRGB(0, 0) & 255).isEqualTo(blue + 20);
        var undo = body(browser.post(path + "/history-actions", Map.of("action", "UNDO", "baseRevision", 4),
                null, true), 200);
        assertThat(undo.at("/document/layers/0/rotation").asDouble()).isEqualTo(-90);
        UUID cropped = UUID.fromString(undo.at("/document/layers/0/assetId").asString());
        assertThat(assets.readPixels(owner, cropped).getRGB(0, 0) & 255).isEqualTo(blue);
    }

    @Test
    void rejectsUnownedStaleOrTamperedDraftsBeforeWritingAnything() throws Exception {
        registerAndLogin("DraftBoundaryMember");
        UUID id = UUID.fromString(createProject(browser, "计划访问范围"));
        String path = "/projects/" + id;
        var original = body(browser.post(path + "/plans", Map.of("baseRevision", 1,
                "instruction", "调亮 15%，再复制当前图层"), null, true), 201);
        String drafts = "/plans/" + original.path("id").asString() + "/drafts";
        var params = Map.of("brightness", 8);
        var change = Map.of("stepId", "step-1", "params", params);
        var request = Map.of("baseRevision", 1, "changes", List.of(change));
        assertThat(browser.post(drafts, request, null, false).statusCode()).isEqualTo(403);
        var other = new EditorBrowser(port);
        assertThat(other.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        other.loadCsrf();
        assertThat(body(other.post(drafts, request, null, true), 404).path("code").asString()).isEqualTo("PLAN_NOT_FOUND");
        for (var changes : List.of(List.of(), List.of(change, change),
                List.of(Map.of("stepId", "unknown", "params", params)),
                List.of(Map.of("stepId", "step-2", "params", Map.of())),
                List.of(Map.of("stepId", "step-1", "params", params, "layerId", UUID.randomUUID())),
                List.of(Map.of("stepId", "step-1", "params", params, "toolId", "remove")),
                List.of(Map.of("stepId", "step-1", "params", params, "dependsOn", List.of("step-2"))))) {
            var invalid = Map.of("baseRevision", 1, "changes", changes);
            assertThat(body(browser.post(drafts, invalid, null, true), 422).path("code").asString()).isEqualTo("INVALID_PLAN");
        }
        for (var invalid : List.of(Map.of("brightness", 101), Map.of("saturation", "15"), Map.of("extra", 1))) {
            var changes = List.of(Map.of("stepId", "step-1", "params", invalid));
            assertThat(body(browser.post(drafts, Map.of("baseRevision", 1, "changes", changes), null, true), 422)
                    .path("code").asString()).isEqualTo("INVALID_TOOL_PARAMETERS");
        }
        var wrongRevision = Map.of("baseRevision", 2, "changes", List.of(change));
        assertThat(body(browser.post(drafts, wrongRevision, null, true), 409).path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM edit_plan WHERE project_id = ?", Long.class, id)).isOne();
        var revised = body(browser.post(drafts, request, null, true), 201);
        assertThat(revised.at("/steps/1")).isEqualTo(original.at("/steps/1"));
        String revisedPath = "/plans/" + revised.path("id").asString();
        body(browser.post(path + "/rename", Map.of("baseRevision", 1, "title", "另一窗口改名"), null, true), 200);
        assertThat(body(browser.post(drafts, request, null, true), 409).path("code").asString()).isEqualTo("REVISION_CONFLICT");
        assertThat(body(browser.post(revisedPath + "/confirmations", Map.of(), null, true), 409).path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM run WHERE project_id = ?", Long.class, id)).isZero();
    }

    @Test
    void rechecksLaterCropsAndTransformedPositionsAgainstEarlierEditedSteps() throws Exception {
        String owner = "DraftGeometryMember";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "连续裁剪"));
        String path = "/projects/" + id;
        var plan = body(browser.post(path + "/plans", Map.of("baseRevision", 1,
                "instruction", "右侧裁掉 10%，再从左侧裁掉 10%"), null, true), 201);
        var crop = Map.of("x", 0, "y", 0, "width", 500, "height", 768);
        var changes = List.of(Map.of("stepId", "step-1", "params", crop));
        String drafts = "/plans/" + plan.path("id").asString() + "/drafts";
        var error = body(browser.post(drafts, Map.of("baseRevision", 1, "changes", changes), null, true), 422);
        assertThat(error.path("code").asString()).isEqualTo("INVALID_PLAN");
        assertThat(error.path("message").asString()).contains("第 2 步", "裁剪区域超出");

        UUID layer = editor.get(owner, id).document().layers().getFirst().id();
        String instruction = "先移动，再旋转";
        doReturn(List.of(new PlanStep("move", "move", layer, Map.of("x", 1_999_800, "y", 0), List.of()),
                new PlanStep("turn", "rotate", layer, Map.of("degrees", 0), List.of("move"))))
                .when(planner).plan(eq(instruction), any(), any());
        var moved = body(browser.post(path + "/plans", Map.of("baseRevision", 1, "instruction", instruction), null, true), 201);
        var rotation = List.of(Map.of("stepId", "turn", "params", Map.of("degrees", 90)));
        var invalid = body(browser.post("/plans/" + moved.path("id").asString() + "/drafts",
                Map.of("baseRevision", 1, "changes", rotation), null, true), 422);
        assertThat(invalid.path("code").asString()).isEqualTo("LAYER_POSITION_OUT_OF_RANGE");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM edit_plan WHERE project_id = ?", Long.class, id))
                .isEqualTo(2);
        assertThat(getRevision(path)).isEqualTo(1);
    }

    @Test
    void transformAndCanvasCropEachCommitOneVersionAndMoveEvenHiddenLayers() throws Exception {
        String owner = "TransformMember";
        registerAndLogin(owner);
        UUID id = UUID.fromString(createProject(browser, "图层变换与画布裁剪"));
        String path = "/projects/" + id;
        var source = editor.get(owner, id).document().layers().getFirst();
        String layer = source.id().toString();
        var transformed = applyTool(path, 1, layer, "transform",
                Map.of("x", 24.5, "y", 10, "rotation", -30, "scaleX", 1.5, "scaleY", 0.25));
        assertThat(transformed.at("/document/layers/0/scaleX").asDouble()).isEqualTo(1.5);
        assertThat(editor.get(owner, id).document().layers()).containsExactly(
                new Layer(source.id(), source.assetId(), source.name(), 24.5, 10, -30, true, 1.5, 0.25, 1, false));
        var added = body(browser.post(path + "/layers", Map.of("baseRevision", 2, "assetId", source.assetId()),
                null, true), 200);
        String top = added.at("/document/layers/1/id").asString();
        var beforeCrop = applyTool(path, 3, top, "visibility", Map.of("visible", false));
        int width = beforeCrop.at("/document/width").asInt();
        rejectTool(path, 4, source.id(), "cropCanvas", Map.of("x", 1, "y", 0, "width", width, "height", 100),
                "INVALID_CANVAS_CROP");
        var cropped = applyTool(path, 4, layer, "cropCanvas", Map.of("x", 20, "y", 30, "width", 500, "height", 400));
        assertThat(editor.get(owner, id).document()).isEqualTo(new CanvasDocument(2, 500, 400, List.of(
                new Layer(source.id(), source.assetId(), source.name(), 4.5, -20, -30, true, 1.5, 0.25, 1, false),
                new Layer(UUID.fromString(top), source.assetId(), added.at("/document/layers/1/name").asString(),
                        -20, -30, 0, false))));
        var undo = body(browser.post(path + "/history-actions", Map.of("action", "UNDO", "baseRevision", 5),
                null, true), 200);
        assertThat(undo.path("document")).isEqualTo(beforeCrop.path("document"));
        var redo = body(browser.post(path + "/history-actions", Map.of("action", "REDO", "baseRevision", 6),
                null, true), 200);
        assertThat(redo.path("document")).isEqualTo(cropped.path("document"));
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM project_version WHERE project_id = ?",
                Long.class, id)).isEqualTo(5);
    }

    @Test
    void onlyManualUnlockAllowsEditingALockedLayerAndPlansCannotBypassIt() throws Exception {
        registerAndLogin("LockedLayerMember");
        UUID id = UUID.fromString(createProject(browser, "锁定保护"));
        String path = "/projects/" + id;
        String layer = body(browser.get(path), 200).at("/document/layers/0/id").asString();
        UUID lockedId = UUID.fromString(layer);
        var copy = applyTool(path, 1, layer, "duplicate", Map.of());
        UUID freeId = UUID.fromString(copy.at("/document/layers/1/id").asString());
        var locked = applyTool(path, 2, layer, "lock", Map.of("locked", true));
        assertThat(locked.at("/document/layers/0/locked").asBoolean()).isTrue();
        rejectTool(path, 3, lockedId, "move", Map.of("x", 4, "y", 10), "LAYER_LOCKED");
        rejectTool(path, 3, lockedId, "remove", Map.of(), "LAYER_LOCKED");
        rejectTool(path, 3, lockedId, "lock", Map.of("locked", true), "LAYER_LOCKED");
        Map<String, Object> crop = Map.of("x", 1, "y", 3, "width", 100, "height", 200);
        rejectTool(path, 3, freeId, "cropCanvas", crop, "LAYER_LOCKED");

        String instruction = "把不透明度设为50%";
        var request = Map.of("baseRevision", 3, "layerId", lockedId, "instruction", instruction);
        assertThat(body(browser.post(path + "/plans", request, null, true), 422).path("code").asString())
                .isEqualTo("LAYER_LOCKED");
        verify(planner, never()).plan(eq(instruction), any(), any());
        // 用户选择未锁定的图层时，仍要逐步检查模型实际返回的目标及工具。
        for (var step : List.of(
                new PlanStep("s1", "lock", freeId, Map.of("locked", true), List.of()),
                new PlanStep("s2", "lock", lockedId, Map.of("locked", false), List.of()),
                new PlanStep("s3", "cropCanvas", freeId, crop, List.of()),
                new PlanStep("s4", "opacity", lockedId, Map.of("opacity", 0.5), List.of()))) {
            String prompt = "模拟越权计划 " + step.id();
            doReturn(List.of(step)).when(planner).plan(eq(prompt), any(), any());
            var attempted = Map.of("baseRevision", 3, "layerId", freeId, "instruction", prompt);
            assertThat(body(browser.post(path + "/plans", attempted, null, true), 422).path("code").asString())
                    .isEqualTo(step.toolId().equals("opacity") ? "LAYER_LOCKED" : "INVALID_PLAN");
        }
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM run WHERE project_id = ?", Long.class, id)).isEqualTo(2);
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM edit_plan WHERE project_id = ?", Long.class, id)).isZero();
        var unlocked = applyTool(path, 3, layer, "lock", Map.of("locked", false));
        assertThat(unlocked.path("document")).isEqualTo(copy.path("document"));
        var draft = body(browser.post(path + "/plans", Map.of("baseRevision", 4, "layerId", lockedId,
                "instruction", instruction), null, true), 201);
        assertThat(draft.at("/steps/0/params/opacity").asDouble()).isEqualTo(0.5);
        assertThat(getRevision(path)).isEqualTo(4);
        String confirm = "/plans/" + draft.path("id").asString() + "/confirmations";
        waitForSuccess(browser, body(browser.post(confirm, Map.of(), null, true), 202).path("runId").asString());
        var updated = body(browser.get(path), 200);
        assertThat(updated.path("revision").asLong()).isEqualTo(5);
        assertThat(updated.at("/document/layers/0/opacity").asDouble()).isEqualTo(0.5);
        assertThat(updated.at("/document/layers/1")).isEqualTo(copy.at("/document/layers/1"));
    }

    private JsonNode applyTool(String path, int revision, String layer, String tool, Map<String, ?> params) throws Exception {
        var request = Map.of("baseRevision", revision, "layerId", layer, "toolId", tool, "params", params);
        String run = body(browser.post(path + "/tool-runs", request, null, true), 202).path("runId").asString();
        waitForSuccess(browser, run);
        var updated = body(browser.get(path), 200);
        assertThat(updated.path("revision").asLong()).isEqualTo(revision + 1);
        return updated;
    }

    private void rejectTool(String path, int revision, UUID layer, String tool, Map<String, ?> params, String code)
            throws Exception {
        var request = Map.of("baseRevision", revision, "layerId", layer, "toolId", tool, "params", params);
        assertThat(body(browser.post(path + "/tool-runs", request, null, true), 422).path("code").asString())
                .isEqualTo(code);
    }

    @Test
    void deletesOnlyTheConfirmedRevisionAndKeepsSharedAssets() throws Exception {
        assertThat(browser.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        String id = createProject(browser, "生成图片");
        String path = "/projects/" + id;
        String asset = body(browser.get(path), 200).at("/document/layers/0/assetId").asString();
        String sibling = body(browser.post("/projects", Map.of("title", "生成图片", "assetId", asset),
                null, true), 201).path("id").asString();
        body(browser.post(path + "/layers", Map.of("baseRevision", 1, "assetId", asset), null, true), 200);
        var draft = body(browser.post(path + "/plans", Map.of("baseRevision", 2,
                "instruction", "调亮 15%"), null, true), 201);

        assertThat(browser.delete(path + "?baseRevision=2", false).statusCode()).isEqualTo(403);
        assertThat(body(browser.delete(path + "?baseRevision=1", true), 409).path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(getRevision(path)).isEqualTo(2);
        assertThat(browser.delete(path + "?baseRevision=2", true).statusCode()).isEqualTo(204);
        assertThat(browser.get(path).statusCode()).isEqualTo(404);
        assertThat(body(browser.get("/projects"), 200).valueStream().map(project -> project.path("id").asString()))
                .contains(sibling).doesNotContain(id);
        assertThat(browser.get("/assets/" + asset + "/content").statusCode()).isEqualTo(200);
        assertThat(browser.post(path + "/history-actions", Map.of("action", "UNDO", "baseRevision", 2),
                null, true).statusCode()).isEqualTo(404);
        String confirmation = "/plans/" + draft.path("id").asString() + "/confirmations";
        assertThat(browser.post(confirmation, Map.of(), null, true).statusCode()).isEqualTo(404);
    }

    @Test
    void discardsPlansWhenTheProjectWasDeletedDuringPlanning() throws Exception {
        assertThat(browser.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        String id = createProject(browser, "规划中的作品");
        String path = "/projects/" + id;
        String instruction = "旋转 90 度";
        doAnswer(invocation -> {
            assertThat(browser.delete(path + "?baseRevision=1", true).statusCode()).isEqualTo(204);
            return invocation.callRealMethod();
        }).when(planner).plan(eq(instruction), any(), any());

        var response = browser.post(path + "/plans",
                Map.of("baseRevision", 1, "instruction", instruction), null, true);
        assertThat(body(response, 404).path("code").asString()).isEqualTo("PROJECT_NOT_FOUND");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM edit_plan WHERE project_id = ?",
                Long.class, UUID.fromString(id))).isZero();
    }

    @Test
    void preventsDeletionUntilTheQueuedEditIsCancelled() throws Exception {
        assertThat(browser.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        String id = createProject(browser, "排队中的作品");
        UUID runId = transactions.execute(transaction -> {
            UUID queued = jobs.createRun(BOOTSTRAP_USERNAME, UUID.fromString(id), null, 1L, "TOOL", Map.of());
            jobs.database().update("UPDATE job SET available_at = now() + interval '1 hour' WHERE run_id = ?", queued);
            return queued;
        });
        String path = "/projects/" + id + "?baseRevision=1";
        assertThat(body(browser.delete(path, true), 409).path("code").asString()).isEqualTo("PROJECT_BUSY");
        assertThat(getRevision("/projects/" + id)).isEqualTo(1);
        runs.cancel(BOOTSTRAP_USERNAME, runId);
        assertThat(browser.delete(path, true).statusCode()).isEqualTo(204);
    }

    @Test
    void resumesAnExpiredWorkerLease() {
        UUID runId = transactions.execute(transaction -> {
            UUID id = jobs.createRun("lease-fixture", null, null, null, "GENERATION",
                    new RunService.GenerationRequest("蓝色山谷", 1));
            jobs.database().update("""
                    UPDATE job SET status = 'RUNNING', lease_until = now() - interval '1 second',
                    lease_token = ?, attempts = 1 WHERE run_id = ?
                    """, UUID.randomUUID(), id);
            return id;
        });

        var completed = await().atMost(Duration.ofSeconds(12)).until(() -> runs.get("lease-fixture", runId),
                run -> "SUCCEEDED".equals(run.status()));
        assertThat(completed.assetIds()).hasSize(1);
        assertThat(jobs.database().queryForObject("SELECT attempts FROM job WHERE run_id = ?", Integer.class, runId))
                .isEqualTo(2);
    }

    @Test
    void pollingKeepsTheSubmittedModelAndUsesTheFirstCandidatesActualSize() throws Exception {
        String owner = "PollHistoryMember";
        registerAndLogin(owner);
        String prompt = "恢复上次生图轮询";
        String ticket = UUID.randomUUID().toString();
        var first = new ByteArrayOutputStream();
        var second = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(37, 19, BufferedImage.TYPE_INT_RGB), "png", first);
        ImageIO.write(new BufferedImage(21, 24, BufferedImage.TYPE_INT_RGB), "png", second);
        doReturn(new GenerationResult(ticket, List.of(first.toByteArray(), second.toByteArray())))
                .when(imageProvider).poll(ticket);
        UUID runId = transactions.execute(tx -> {
            UUID id = jobs.createRun(owner, null, null, null, "GENERATION", new RunService.GenerationRequest(prompt, 2));
            jobs.database().update("UPDATE run SET generation_model = 'previous-model' WHERE id = ?", id);
            jobs.database().update("""
                    UPDATE job SET provider_ticket = ?, provider_started_at = now(), provider_intent = true
                    WHERE run_id = ?
                    """, ticket, id);
            return id;
        });
        var snapshot = waitForSuccess(browser, runId.toString());
        var item = body(browser.get("/generations"), 200).at("/items/0");
        assertThat(item.path("model").asString()).isEqualTo("previous-model");
        assertThat(item.path("width").asInt()).isEqualTo(37);
        assertThat(item.path("height").asInt()).isEqualTo(19);
        // 已打开的历史详情依靠运行快照和事件更新，不能一直显示排队时的空值。
        var event = JSON.valueToTree(jobs.events(owner, runId, 0).getLast());
        for (String field : List.of("model", "width", "height")) {
            assertThat(snapshot.path(field)).isEqualTo(item.path(field));
            assertThat(event.path(field)).isEqualTo(item.path(field));
        }
        verify(imageProvider).poll(ticket);
        verify(imageProvider, never()).submit(prompt, 2);
    }

    @Test
    void cancellationStopsAQueuedJob() {
        UUID runId = transactions.execute(transaction -> {
            UUID id = jobs.createRun("cancel-fixture", null, null, null, "GENERATION",
                    new RunService.GenerationRequest("城市夜景", 1));
            jobs.database().update("UPDATE job SET available_at = now() + interval '1 hour' WHERE run_id = ?", id);
            return id;
        });

        assertThat(runs.cancel("cancel-fixture", runId).status()).isEqualTo("CANCELLED");
        assertThat(jobs.database().queryForObject("SELECT status FROM job WHERE run_id = ?", String.class, runId))
                .isEqualTo("CANCELLED");
        assertThat(runs.get("cancel-fixture", runId).assetIds()).isEmpty();
    }

    @Test
    void showsTheProviderAuthenticationFailureOnTheGenerationRun() throws Exception {
        String prompt = "鉴权失败测试";
        String message = "百炼鉴权失败，请检查 DASHSCOPE_API_KEY 是否有效，并确认地域和服务地址匹配";
        doThrow(new ProviderException(message, false)).when(imageProvider).submit(prompt, 4);

        assertThat(browser.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        browser.loadCsrf();
        String runId = body(browser.post("/generations", Map.of("prompt", prompt, "count", 4),
                UUID.randomUUID().toString(), true), 202).path("runId").asString();

        JsonNode failed = await().atMost(Duration.ofSeconds(12)).pollInterval(Duration.ofMillis(100)).until(
                () -> body(browser.get("/runs/" + runId), 200), node -> "FAILED".equals(node.path("status").asString()));
        assertThat(failed.path("message").asString()).isEqualTo(message);
        assertThat(failed.path("assetIds").isEmpty()).isTrue();
    }

    @Test
    void restoresOnlyTheOwnersGenerationAfterLoginWithoutResubmitting() throws Exception {
        assertThat(browser.get("/generations").statusCode()).isEqualTo(401);
        assertThat(browser.get("/runs/active").statusCode()).isEqualTo(401);
        String owner = "HistoryMember";
        String password = registerAndLogin(owner);
        var empty = body(browser.get("/generations"), 200).path("items");
        assertThat(empty.isArray()).isTrue();
        assertThat(empty.isEmpty()).isTrue();

        String prompt = "湖畔晚霞，倒影清晰";
        String id = body(browser.post("/generations", Map.of("prompt", prompt, "count", 4), null, true), 202)
                .path("runId").asString();
        JsonNode result = waitForSuccess(browser, id);
        assertThat(result.path("assetIds").size()).isEqualTo(4);
        assertThat(browser.post("/auth/logout", Map.of(), null, true).statusCode()).isEqualTo(204);
        assertThat(browser.login(owner, password).statusCode()).isEqualTo(204);

        var page = body(browser.get("/generations"), 200);
        assertThat(page.path("items").size()).isEqualTo(1);
        var item = page.at("/items/0");
        assertThat(item.propertyNames()).containsExactlyInAnyOrder(
                "runId", "createdAt", "status", "assetIds", "prompt", "count", "lastEventSequence",
                "model", "width", "height");
        assertThat(item.path("runId").asString()).isEqualTo(id);
        Instant created = jobs.database().queryForObject("SELECT created_at FROM run WHERE id = ?",
                OffsetDateTime.class, UUID.fromString(id)).toInstant();
        assertThat(Instant.parse(item.path("createdAt").asString())).isEqualTo(created);
        assertThat(item.path("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(item.path("prompt").asString()).isEqualTo(prompt);
        assertThat(item.path("count").asInt()).isEqualTo(4);
        assertThat(item.path("model").asString()).isEqualTo("mock");
        assertThat(item.path("width").asInt()).isEqualTo(768);
        assertThat(item.path("height").asInt()).isEqualTo(768);
        assertThat(item.path("assetIds")).isEqualTo(result.path("assetIds"));
        assertThat(item.path("lastEventSequence").asLong()).isEqualTo(result.path("lastEventSequence").asLong());
        assertThat(body(browser.get("/generations"), 200)).isEqualTo(page);
        assertThat(body(browser.get("/runs/active"), 200).isEmpty()).isTrue();
        assertThat(body(browser.get("/runs/" + id), 200)).isEqualTo(result);
        verify(imageProvider).submit(prompt, 4);

        var other = new EditorBrowser(port);
        assertThat(other.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        assertThat(body(other.get("/generations"), 200).path("items").valueStream()
                .map(row -> row.path("runId").asString())).doesNotContain(id);
        assertThat(body(other.get("/generations?before=" + id), 400).path("code").asString())
                .isEqualTo("INVALID_CURSOR");
        assertThat(other.get("/runs/" + id).statusCode()).isEqualTo(404);
        assertThat(other.get("/assets/" + item.at("/assetIds/0").asString() + "/content").statusCode()).isEqualTo(404);
    }

    @Test
    void pagesGenerationHistoryAcrossEqualTimestampsAndNewerInsertions() throws Exception {
        String owner = "PageMember";
        registerAndLogin(owner);
        // 同一事务内 now() 相同，分页必须用第二排序键区分这些任务。
        transactions.executeWithoutResult(tx -> {
            for (int i = 1; i <= 9; i++) {
                jobs.database().update("""
                        INSERT INTO run(id, owner_id, kind, status, payload, created_at)
                        VALUES (?, ?, 'GENERATION', 'CANCELLED', '{"prompt":"旧图","count":1}', now() - interval '1 day')
                        """, new UUID(0, i), owner);
            }
        });
        var first = body(browser.get("/generations"), 200);
        assertThat(first.at("/items/0/model").isNull()).isTrue();
        assertThat(first.at("/items/0/width").isNull()).isTrue();
        assertThat(first.at("/items/0/height").isNull()).isTrue();
        assertThat(first.path("items").valueStream().map(row -> UUID.fromString(row.path("runId").asString())))
                .containsExactly(new UUID(0, 9), new UUID(0, 8), new UUID(0, 7), new UUID(0, 6),
                        new UUID(0, 5), new UUID(0, 4), new UUID(0, 3), new UUID(0, 2));
        String cursor = first.path("nextCursor").asString();
        assertThat(cursor).isEqualTo(new UUID(0, 2).toString());
        // 新记录的 ID 反而最小，先按时间排序，且翻页时不能混入新记录。
        UUID latest = new UUID(0, 0);
        jobs.database().update("""
                INSERT INTO run(id, owner_id, kind, status, payload)
                VALUES (?, ?, 'GENERATION', 'FAILED', '{"prompt":"新图","count":2}')
                """, latest, owner);
        assertThat(body(browser.get("/generations?limit=1"), 200).at("/items/0/runId").asString())
                .isEqualTo(latest.toString());
        var last = body(browser.get("/generations?limit=1&before=" + cursor), 200);
        assertThat(last.path("items").valueStream().map(row -> row.path("runId").asString()))
                .containsExactly(new UUID(0, 1).toString());
        assertThat(last.path("nextCursor").isMissingNode() || last.path("nextCursor").isNull()).isTrue();
        assertThat(body(browser.get("/generations?limit=30"), 200).path("items").size()).isEqualTo(10);
        assertThat(body(browser.get("/runs/active"), 200).isEmpty()).isTrue();
        for (String limit : List.of("0", "-1", "31")) {
            assertThat(body(browser.get("/generations?limit=" + limit), 400).path("code").asString())
                    .isEqualTo("INVALID_LIMIT");
        }
        assertThat(body(browser.get("/generations?limit=abc"), 400).path("code").asString()).isEqualTo("BAD_REQUEST");
        for (String invalid : List.of("not-a-uuid", UUID.randomUUID().toString())) {
            assertThat(body(browser.get("/generations?before=" + invalid), 400).path("code").asString())
                    .isEqualTo("INVALID_CURSOR");
        }
    }

    @Test
    void listsOnlyOwnedActiveSnapshotsAndKeepsUncertainGenerationsInHistory() throws Exception {
        String owner = "ActiveMember";
        registerAndLogin(owner);
        UUID project = UUID.fromString(createProject(browser, "任务恢复"));
        UUID queued = deferredRun(owner, project, "QUEUED", 1);
        UUID running = deferredRun(owner, null, "RUNNING", 2);
        UUID uncertain = deferredRun(owner, null, "NEEDS_RECONCILIATION", 3);
        deferredRun(BOOTSTRAP_USERNAME, null, "RUNNING", 0);

        var active = body(browser.get("/runs/active"), 200);
        assertThat(active.valueStream().map(row -> row.path("runId").asString()))
                .containsExactly(queued.toString(), running.toString());
        assertThat(active.get(0)).isEqualTo(body(browser.get("/runs/" + queued), 200));
        assertThat(active.get(1)).isEqualTo(body(browser.get("/runs/" + running), 200));
        assertThat(body(browser.get("/generations"), 200).path("items").valueStream()
                .map(row -> row.path("status").asString()))
                .containsExactly("SUCCEEDED", "RUNNING", "NEEDS_RECONCILIATION");
        assertThat(body(browser.get("/generations?before=" + queued), 400).path("code").asString())
                .isEqualTo("INVALID_CURSOR");
        assertThat(body(browser.get("/runs/active"), 200)).isEqualTo(active);
        assertThat(runs.get(owner, uncertain).status()).isEqualTo("NEEDS_RECONCILIATION");
        assertThat(jobs.database().queryForObject("SELECT count(*) FROM run WHERE owner_id = ?", Long.class, owner))
                .isEqualTo(4);
    }

    private String registerAndLogin(String owner) throws Exception {
        String password = UUID.randomUUID().toString();
        browser.loadCsrf();
        assertThat(browser.post("/auth/register", Map.of("username", owner, "password", password), null, true)
                .statusCode()).isEqualTo(201);
        assertThat(browser.login(owner, password).statusCode()).isEqualTo(204);
        browser.loadCsrf();
        return password;
    }

    // 在同一事务内延后领取，避免后台线程抢在 HTTP 断言之前修改任务。
    private UUID deferredRun(String owner, UUID project, String status, int ageMinutes) {
        return transactions.execute(tx -> {
            UUID id = project == null
                    ? jobs.createRun(owner, null, null, null, "GENERATION", new RunService.GenerationRequest("山谷", 2))
                    : jobs.createRun(owner, project, null, 1L, "TOOL", Map.of());
            jobs.database().update("UPDATE job SET available_at = now() + interval '1 hour' WHERE run_id = ?", id);
            jobs.database().update("UPDATE run SET status = ?, created_at = now() - ? * interval '1 minute' WHERE id = ?",
                    status, ageMinutes, id);
            jobs.event(owner, id);
            return id;
        });
    }

    @Test
    void regeneratesSecurityTokenAndRunsAConfirmedPlanWithReplayAndUndo() throws Exception {
        assertThat(browser.get("/projects").statusCode()).isEqualTo(401);
        assertThat(browser.login(BOOTSTRAP_USERNAME, PASSWORD).statusCode()).isEqualTo(204);
        assertThat(browser.post("/generations", Map.of("prompt", "编辑器测试"), null, false).statusCode()).isEqualTo(403);
        browser.loadCsrf();

        String generationKey = UUID.randomUUID().toString();
        var generation = Map.of("prompt", "三色几何山谷", "count", 2);
        var first = browser.post("/generations", generation, generationKey, true);
        String generationRun = body(first, 202).path("runId").asString();
        assertThat(body(browser.post("/generations", generation, generationKey, true), 202).path("runId").asString())
                .isEqualTo(generationRun);
        assertThat(body(browser.post("/generations", Map.of("prompt", "黄昏", "count", 2), generationKey, true), 409)
                .path("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        JsonNode candidates = waitForSuccess(browser, generationRun).path("assetIds");
        assertThat(candidates.size()).isEqualTo(2);

        var project = body(browser.post("/projects", Map.of("title", "集成验收", "assetId", candidates.get(0).asString()),
                UUID.randomUUID().toString(), true), 201);
        String projectPath = "/projects/" + project.path("id").asString();
        long baseline = project.path("revision").asLong();
        var draft = body(browser.post(projectPath + "/plans", Map.of("baseRevision", baseline,
                "instruction", "从右侧裁掉 10%，然后调亮 15%"), UUID.randomUUID().toString(), true), 201);
        assertThat(draft.path("steps").size()).isEqualTo(2);
        assertThat(getRevision(projectPath)).isEqualTo(baseline);
        String confirmPath = "/plans/" + draft.path("id").asString() + "/confirmations";
        String editingRun = body(browser.post(confirmPath, Map.of(), UUID.randomUUID().toString(), true), 202)
                .path("runId").asString();
        assertThat(body(browser.post(confirmPath, Map.of(), UUID.randomUUID().toString(), true), 202).path("runId").asString())
                .isEqualTo(editingRun);
        JsonNode result = waitForSuccess(browser, editingRun);
        assertThat(result.path("completedSteps").asInt()).isEqualTo(2);
        assertThat(getRevision(projectPath)).isEqualTo(baseline + 2);

        var replay = browser.send(browser.request("/runs/" + editingRun + "/events?after=0")
                .header("Last-Event-ID", "2").header("Accept", "text/event-stream").GET().build());
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).contains("id:3", "event:run.updated", "SUCCEEDED").doesNotContain("id:1", "id:2");

        var undo = browser.post(projectPath + "/history-actions", Map.of("action", "UNDO", "baseRevision", baseline + 2),
                UUID.randomUUID().toString(), true);
        assertThat(body(undo, 200).path("revision").asLong()).isEqualTo(baseline + 3);
        var stale = browser.post(projectPath + "/history-actions", Map.of("action", "UNDO", "baseRevision", baseline + 2),
                UUID.randomUUID().toString(), true);
        assertThat(stale.statusCode()).isEqualTo(409);
    }

    private String createProject(EditorBrowser owner, String title) throws Exception {
        owner.loadCsrf();
        String runId = body(owner.post("/generations", Map.of("prompt", "蓝色山谷", "count", 1),
                UUID.randomUUID().toString(), true), 202).path("runId").asString();
        String assetId = waitForSuccess(owner, runId).path("assetIds").get(0).asString();
        return body(owner.post("/projects", Map.of("title", title, "assetId", assetId),
                UUID.randomUUID().toString(), true), 201).path("id").asString();
    }

    private long getRevision(String projectPath) throws Exception {
        return body(browser.get(projectPath), 200).path("revision").asLong();
    }

    private JsonNode waitForSuccess(EditorBrowser owner, String id) {
        return await().atMost(Duration.ofSeconds(18)).pollInterval(Duration.ofMillis(100)).until(
                () -> body(owner.get("/runs/" + id), 200), node -> "SUCCEEDED".equals(node.path("status").asString()));
    }

    static JsonNode body(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as("%s", response.uri().getPath()).isEqualTo(status);
        return JSON.readTree(response.body());
    }

    static class EditorBrowser {

        private final int port;
        private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(5)).build();
        private String csrfHeader;
        private String csrfToken;

        EditorBrowser(int port) {
            this.port = port;
        }

        void loadCsrf() throws Exception {
            var csrf = body(get("/auth/csrf"), 200);
            csrfHeader = csrf.path("headerName").asString();
            csrfToken = csrf.path("token").asString();
        }

        HttpResponse<String> login(String username, String password) throws Exception {
            loadCsrf();
            String form = "username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                    + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
            return send(request("/auth/login").header(csrfHeader, csrfToken)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build());
        }

        HttpResponse<String> get(String path) throws Exception {
            return send(request(path).GET().build());
        }

        HttpResponse<String> delete(String path, boolean includeToken) throws Exception {
            var builder = request(path);
            if (includeToken) {
                builder.header(csrfHeader, csrfToken);
            }
            return send(builder.DELETE().build());
        }

        HttpResponse<String> post(String path, Object data, String key, boolean includeToken) throws Exception {
            return submit(path, "application/json", HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(data)),
                    key, includeToken);
        }

        HttpResponse<String> postBytes(String path, byte[] bytes, String key, boolean includeToken) throws Exception {
            return submit(path, "application/octet-stream", HttpRequest.BodyPublishers.ofByteArray(bytes),
                    key, includeToken);
        }

        private HttpResponse<String> submit(String path, String contentType, HttpRequest.BodyPublisher payload,
                                            String key, boolean includeToken) throws Exception {
            var builder = request(path).header("Content-Type", contentType);
            if (includeToken) {
                builder.header(csrfHeader, csrfToken);
            }
            if (key != null) {
                builder.header("Idempotency-Key", key);
            }
            return send(builder.POST(payload).build());
        }

        private HttpResponse<String> send(HttpRequest request) throws Exception {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                    .timeout(Duration.ofSeconds(12));
        }
    }
}
