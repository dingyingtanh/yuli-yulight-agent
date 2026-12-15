package com.yuli.yulight.job;

import com.yuli.yulight.agent.Planner;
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

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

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
            var builder = request(path).header("Content-Type", "application/json");
            if (includeToken) {
                builder.header(csrfHeader, csrfToken);
            }
            if (key != null) {
                builder.header("Idempotency-Key", key);
            }
            return send(builder.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(data))).build());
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
