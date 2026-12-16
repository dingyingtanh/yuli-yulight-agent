package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.job.EditorWorkflowIntegrationTest.EditorBrowser;
import com.yuli.yulight.provider.GenerationResult;
import com.yuli.yulight.provider.ImageProvider;
import com.yuli.yulight.provider.ProviderException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.yuli.yulight.job.EditorWorkflowIntegrationTest.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 只使用 Mock 图片供应商和自制像素，在独立测试库验证云端任务的授权、额度和异步状态。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"yulight.auth.username=region-cloud-test", "yulight.auth.registration-enabled=true",
                "yulight.provider.type=mock", "yulight.storage.type=local",
                "yulight.storage.local-root=../.build/workflow-assets", "yulight.region.cloud-enabled=true",
                "yulight.jobs.enabled=true", "yulight.jobs.poll-delay-ms=75"})
@EnabledIfEnvironmentVariable(named = "YULIGHT_EDITOR_TEST_JDBC", matches = ".+")
class RegionCloudIntegrationTest {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String SCHEMA = "region_cloud_" + UUID.randomUUID().toString().replace("-", "");
    private static final int SIDE = 768;
    private static final int SOURCE = 0xff416886;
    private static final int RESULT = 0xfffa8123;
    private static final Map<String, Integer> RECT = Map.of("x", 256, "y", 330, "width", 215, "height", 163);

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
    @Autowired
    private JobStore jobs;
    @Autowired
    private TransactionTemplate transactions;
    @MockitoSpyBean
    private ImageProvider provider;

    private final String owner = "Remote" + UUID.randomUUID().toString().substring(0, 8);
    private EditorBrowser client;
    private ProjectView project;
    private String runs;

    @BeforeEach
    void createFixture() throws Exception {
        doReturn(true).when(provider).supportsRegion();
        doReturn(false).when(provider).safeToRepeatSubmission();
        doReturn("wan2.7-image").when(provider).modelName();
        client = new EditorBrowser(port);
        client.loadCsrf();
        var account = Map.of("username", owner, "password", PASSWORD);
        assertThat(client.post("/auth/register", account, null, true).statusCode()).isEqualTo(201);
        assertThat(client.login(owner, PASSWORD).statusCode()).isEqualTo(204);
        client.loadCsrf();
        UUID source = assets.createProcessed(owner, image(SIDE, SOURCE)).id();
        project = editor.create(owner, source, "模拟框选样图");
        runs = "/projects/" + project.id() + "/region-runs";
    }

    private static BufferedImage image(int side, int color) {
        var image = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        int[] row = new int[side];
        Arrays.fill(row, color);
        for (int y = 0; y < side; y++) image.setRGB(0, y, side, 1, row, 0, side);
        return image;
    }

    private static GenerationResult result(String ticket, int side) throws IOException {
        var png = new ByteArrayOutputStream();
        ImageIO.write(image(side, RESULT), "png", png);
        return new GenerationResult(ticket, List.of(png.toByteArray()));
    }

    private static Map<String, Object> replace(ProjectView target, boolean consent, String prompt) {
        return Map.of("layerId", target.document().layers().getFirst().id(), "baseRevision", target.revision(),
                "rect", RECT, "operation", "REPLACE", "cloud", true, "confirmed", consent, "prompt", prompt);
    }

    private int remaining() throws Exception {
        String url = "/projects/" + project.id() + "/region-options?layerId="
                + project.document().layers().getFirst().id() + "&baseRevision=1";
        var options = body(client.get(url), 200);
        assertThat(options.path("cloudEnabled").asBoolean()).isTrue();
        return options.path("remaining").asInt();
    }

    private String submit(Object request, String key) throws Exception {
        return body(client.post(runs, request, key, true), 200).path("runId").asString();
    }

    private JsonNode finished(String id, String status) {
        var completed = await().atMost(Duration.ofSeconds(18)).pollInterval(Duration.ofMillis(75)).until(
                () -> body(client.get("/runs/" + id), 200),
                run -> !List.of("QUEUED", "RUNNING").contains(run.path("status").asString()));
        assertThat(completed.path("status").asString()).as("模拟框选任务 %s", completed).isEqualTo(status);
        return completed;
    }

    @Test
    void requiresConsentInstructionAndIdempotencyKeyBeforeChargingQuota() throws Exception {
        var request = replace(project, true, "换成橙子");
        String key = UUID.randomUUID().toString();
        body(client.post(runs, request, null, true), 400);
        body(client.post(runs, replace(project, false, "换成橙子"), key, true), 403);
        body(client.post(runs, replace(project, true, "  "), key, true), 422);
        assertThat(remaining()).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run WHERE owner_id = ?", Integer.class, owner)).isZero();
        verify(provider, never()).submitRegion(any(), any(), any());
    }

    @Test
    void transparentPixelOutsideSelectionBlocksTransferBeforeQuotaReservation() throws Exception {
        var source = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_ARGB);
        int[] row = new int[SIDE];
        Arrays.fill(row, 0xff123456);
        for (int y = 0; y < SIDE; y++) source.setRGB(0, y, SIDE, 1, row, 0, SIDE);
        source.setRGB(0, 0, 0x00112233);
        var target = editor.create(owner, assets.createProcessed(owner, source).id(), "局部透明");
        var path = "/projects/" + target.id() + "/region-runs";
        body(client.post(path, replace(target, true, "换成橙子"), UUID.randomUUID().toString(), true), 422);
        assertThat(remaining()).isEqualTo(5);
        verify(provider, never()).submitRegion(any(), any(), any());
    }

    @Test
    void submitsOncePollsAnExistingTicketAndCompositesOnlyTheSelectedPixels() throws Exception {
        String ticket = UUID.randomUUID().toString();
        var response = result(ticket, SIDE);
        var release = new CountDownLatch(1);
        doReturn(new GenerationResult(ticket, List.of())).when(provider).submitRegion(any(), any(), any());
        doAnswer(invocation -> {
            if (!release.await(15, TimeUnit.SECONDS)) throw new ProviderException("模拟查询超时", false);
            return response;
        }).when(provider).poll(ticket);
        var request = replace(project, true, "换成橙子");
        var key = UUID.randomUUID().toString();
        String id = submit(request, key);
        try {
            // 等到票据已持久化，再用同一账号的另一件作品验证并发上限。
            await().atMost(Duration.ofSeconds(10)).until(() -> ticket.equals(jdbc.queryForObject(
                    "SELECT provider_ticket FROM job WHERE run_id = ?", String.class, UUID.fromString(id))));
            assertThat(submit(request, key)).isEqualTo(id);
            body(client.post(runs, replace(project, true, "换成苹果"), key, true), 409);
            body(client.post("/runs/" + id + "/cancellations", Map.of(), null, true), 409);
            var other = editor.create(owner, project.document().layers().getFirst().assetId(), "同账号另一件作品");
            body(client.post("/projects/" + other.id() + "/region-runs", replace(other, true, "改成蓝色"),
                    UUID.randomUUID().toString(), true), 429);
            assertThat(remaining()).isEqualTo(4);
        } finally {
            release.countDown();
        }
        var completed = finished(id, "SUCCEEDED");
        assertThat(completed.path("assetIds").size()).isOne();
        var sent = ArgumentCaptor.forClass(BufferedImage.class);
        var box = ArgumentCaptor.forClass(int[].class);
        var prompt = ArgumentCaptor.forClass(String.class);
        verify(provider).submitRegion(sent.capture(), box.capture(), prompt.capture());
        verify(provider).poll(ticket);
        assertThat(sent.getValue().getWidth()).isEqualTo(SIDE);
        assertThat(sent.getValue().getHeight()).isEqualTo(SIDE);
        assertThat(box.getValue()).containsExactly(256, 330, 471, 493);
        assertThat(prompt.getValue()).contains("换成橙子");
        assertThat(editor.get(owner, project.id())).isEqualTo(project);
        UUID asset = UUID.fromString(completed.at("/assetIds/0").asString());
        var preview = assets.readPixels(owner, asset);
        int[] expected = new int[SIDE];
        for (int y = 0; y < SIDE; y++) {
            Arrays.fill(expected, SOURCE);
            if (y >= 330 && y < 493) Arrays.fill(expected, 256, 471, RESULT);
            assertThat(preview.getRGB(0, y, SIDE, 1, null, 0, SIDE)).as("候选第 %d 行", y).isEqualTo(expected);
        }
        body(client.post(runs + "/" + id + "/apply", Map.of("baseRevision", 1), UUID.randomUUID().toString(), true), 200);
        assertThat(editor.get(owner, project.id()).document().layers().getFirst().assetId()).isEqualTo(asset);
        assertThat(assets.readPixels(owner, project.document().layers().getFirst().assetId()).getRGB(300, 400))
                .isEqualTo(SOURCE);
    }

    @Test
    void transientPollFailureKeepsTheOriginalTicketAndAccountSlot() throws Exception {
        String ticket = UUID.randomUUID().toString();
        doReturn(new GenerationResult(ticket, List.of())).when(provider).submitRegion(any(), any(), any());
        doThrow(new ProviderException("模拟查询超时", false)).doReturn(result(ticket, SIDE))
                .when(provider).poll(ticket);
        var request = replace(project, true, "换成苹果");
        String id = submit(request, UUID.randomUUID().toString());
        // 首次查询结束后，服务器应只安排原票据的下次查询，且此时仍占用唯一的并发名额。
        var status = await().atMost(Duration.ofSeconds(12)).until(() -> jdbc.query("""
                SELECT status FROM job WHERE run_id = ? AND attempts >= 2 AND status <> 'RUNNING'
                """, (rows, i) -> rows.getString(1), UUID.fromString(id)).stream().findFirst().orElse(null),
                value -> value != null);
        assertThat(status).isEqualTo("QUEUED");
        body(client.post(runs, request, UUID.randomUUID().toString(), true), 429);
        finished(id, "SUCCEEDED");
        assertThat(remaining()).isEqualTo(4);
        verify(provider).submitRegion(any(), any(), any());
        verify(provider, times(2)).poll(ticket);
    }

    @Test
    void unknownSubmissionAndExplicitFailuresAreNotResentAndStillCountTowardTheLimit() throws Exception {
        doThrow(new ProviderException("提交后断线", true), new ProviderException("模拟拒绝", false, true))
                .when(provider).submitRegion(any(), any(), any());
        var request = replace(project, true, "换成橙子");
        var key = UUID.randomUUID().toString();
        String id = submit(request, key);
        finished(id, "NEEDS_RECONCILIATION");
        assertThat(submit(request, key)).isEqualTo(id);
        body(client.post("/runs/" + id + "/retries", Map.of(), null, true), 409);
        var cancelled = body(client.post("/runs/" + id + "/cancellations", Map.of(), null, true), 200);
        assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
        verify(provider).submitRegion(any(), any(), any());
        assertThat(remaining()).isEqualTo(4);
        for (int i = 0; i < 4; i++) {
            String failed = submit(request, UUID.randomUUID().toString());
            finished(failed, "FAILED");
            body(client.post("/runs/" + failed + "/retries", Map.of(), null, true), 409);
        }
        assertThat(remaining()).isZero();
        body(client.post(runs, request, UUID.randomUUID().toString(), true), 429);
        verify(provider, times(5)).submitRegion(any(), any(), any());
        verify(provider, never()).poll(any());
        assertThat(editor.get(owner, project.id())).isEqualTo(project);

        // 在独立测试库中把五次入队移到北京时间前一天的最后一秒，验证额度按本地自然日恢复。
        var zone = ZoneId.of("Asia/Shanghai");
        var previous = LocalDate.now(zone).atStartOfDay(zone).minusSeconds(1).toOffsetDateTime();
        assertThat(jdbc.update("UPDATE run SET created_at = ? WHERE owner_id = ?", previous, owner)).isEqualTo(5);
        assertThat(remaining()).isEqualTo(5);
    }

    @Test
    void expiredLeaseWithSubmissionIntentButNoTicketDoesNotContactTheProviderAgain() {
        UUID id = transactions.execute(tx -> {
            UUID runId = jobs.createRun(owner, project.id(), null, 1L, RegionRuns.CLOUD, replace(project, true, "换成橙子"));
            jdbc.update("""
                    UPDATE job SET status = 'RUNNING', lease_until = now() - interval '1 second',
                        lease_token = ?, attempts = 1, provider_intent = true, provider_started_at = now()
                    WHERE run_id = ?
                    """, UUID.randomUUID(), runId);
            return runId;
        });
        finished(id.toString(), "NEEDS_RECONCILIATION");
        assertThat(jdbc.queryForObject("SELECT attempts FROM job WHERE run_id = ?", Integer.class, id)).isEqualTo(2);
        verify(provider, never()).submitRegion(any(), any(), any());
        verify(provider, never()).poll(any());
    }

    @Test
    void rollsBackCandidateIfAnotherEditCompletesWhileTheProviderIsWorking() throws Exception {
        var response = result(null, SIDE);
        var layer = project.document().layers().getFirst();
        doAnswer(invocation -> {
            editor.addLayer(owner, project.id(), 1, layer.assetId(), "另一个窗口添加的图层");
            return response;
        }).when(provider).submitRegion(any(), any(), any());
        String id = submit(replace(project, true, "换成橙子"), UUID.randomUUID().toString());
        assertThat(finished(id, "CONFLICTED").path("assetIds").isEmpty()).isTrue();
        var current = editor.get(owner, project.id());
        assertThat(current.revision()).isEqualTo(2);
        assertThat(current.document().layers().getFirst()).isEqualTo(layer);
        assertThat(current.document().layers().getLast().name()).isEqualTo("另一个窗口添加的图层");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset WHERE owner_id = ?", Integer.class, owner)).isOne();
    }

    @Test
    void eraseUsesADefaultInstructionAndRejectsWrongSizeInsteadOfResizingTheResponse() throws Exception {
        doReturn(result(null, 512)).when(provider).submitRegion(any(), any(), any());
        var request = Map.of("layerId", project.document().layers().getFirst().id(), "baseRevision", 1,
                "rect", RECT, "operation", "ERASE", "cloud", true, "confirmed", true);
        String id = submit(request, UUID.randomUUID().toString());
        assertThat(finished(id, "FAILED").path("assetIds").isEmpty()).isTrue();
        var prompt = ArgumentCaptor.forClass(String.class);
        verify(provider).submitRegion(any(), any(), prompt.capture());
        assertThat(prompt.getValue()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset WHERE owner_id = ?", Integer.class, owner)).isOne();
        assertThat(editor.get(owner, project.id())).isEqualTo(project);
    }
}
