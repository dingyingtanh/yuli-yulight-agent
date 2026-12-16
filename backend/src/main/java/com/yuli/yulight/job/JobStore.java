package com.yuli.yulight.job;

import com.yuli.yulight.agent.PlanStep;
import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JobStore {

    private static final String OWNED_RUNS = """
            FROM run r LEFT JOIN asset a ON r.kind = 'GENERATION' AND a.owner_id = r.owner_id
                AND a.id = (r.asset_ids ->> 0)::uuid
            WHERE r.owner_id = ?
            """;
    private static final String VIEW_QUERY = """
            SELECT r.id, r.status, r.last_event_sequence, r.project_id, r.plan_id, r.asset_ids::text, r.message,
                CASE WHEN r.plan_id IS NULL THEN (r.status = 'SUCCEEDED')::int ELSE
                    (SELECT count(*) FROM plan_step WHERE plan_id = r.plan_id AND status = 'SUCCEEDED') END AS completed,
                CASE WHEN r.plan_id IS NULL THEN 1 ELSE
                    (SELECT count(*) FROM plan_step WHERE plan_id = r.plan_id) END AS total,
                r.generation_model, a.width, a.height, r.kind
            """ + OWNED_RUNS;
    private static final String GENERATION_QUERY = """
            SELECT r.id, r.created_at, r.status, r.asset_ids::text, r.payload ->> 'prompt' AS prompt,
                   (r.payload ->> 'count')::integer AS candidate_count, r.last_event_sequence,
                   r.generation_model, a.width, a.height
            """ + OWNED_RUNS + " AND r.kind = 'GENERATION'";
    private static final String GENERATION_ORDER = " ORDER BY r.created_at DESC, r.id DESC LIMIT ?";

    private final JdbcTemplate database;
    private final ObjectMapper json;

    JobStore(JdbcTemplate database, ObjectMapper json) {
        this.database = database;
        this.json = json;
    }

    UUID createRun(String owner, UUID project, UUID plan, Long revision, String kind, Object payload) {
        UUID id = UUID.randomUUID();
        database.update("""
                INSERT INTO run(id, owner_id, project_id, plan_id, expected_revision, kind, payload)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """, id, owner, project, plan, revision, kind, json.writeValueAsString(payload));
        queue(id, 0);
        return id;
    }

    void queue(UUID runId, int position) {
        database.update("INSERT INTO job(run_id, position) VALUES (?, ?) ON CONFLICT DO NOTHING", runId, position);
    }

    RunView view(String owner, UUID runId) {
        return database.query(VIEW_QUERY + " AND r.id = ?", this::viewRow, owner, runId)
                .stream().findFirst().orElseThrow(JobStore::notFound);
    }

    List<RunView> active(String owner) {
        return database.query(VIEW_QUERY + """
                AND r.status IN ('QUEUED', 'RUNNING')
                ORDER BY r.created_at DESC, r.id DESC
                """, this::viewRow, owner);
    }

    List<GenerationPage.Item> generations(String owner, UUID before, int limit) {
        if (before == null) {
            return database.query(GENERATION_QUERY + GENERATION_ORDER, this::generationRow, owner, limit);
        }
        // 使用数据库原始时间和 ID 定位边界，避免浏览器时间精度和同一时刻的多条记录影响翻页。
        var createdAt = database.query("""
                SELECT created_at FROM run WHERE owner_id = ? AND kind = 'GENERATION' AND id = ?
                """, (result, row) -> result.getObject(1, OffsetDateTime.class), owner, before)
                .stream().findFirst().orElseThrow(JobStore::invalidCursor);
        return database.query(GENERATION_QUERY + " AND (r.created_at, r.id) < (?, ?)" + GENERATION_ORDER,
                this::generationRow, owner, createdAt, before, limit);
    }

    RunView event(String owner, UUID runId) {
        database.update("UPDATE run SET last_event_sequence = last_event_sequence + 1 WHERE id = ?", runId);
        RunView snapshot = view(owner, runId);
        database.update("INSERT INTO run_event(run_id, sequence, payload) VALUES (?, ?, CAST(? AS jsonb))",
                runId, snapshot.lastEventSequence(), json.writeValueAsString(snapshot));
        return snapshot;
    }

    List<RunView> events(String owner, UUID runId, long after) {
        return database.query("""
                SELECT e.payload::text FROM run_event e JOIN run r ON r.id = e.run_id
                WHERE r.owner_id = ? AND e.run_id = ? AND e.sequence > ? ORDER BY e.sequence LIMIT 100
                """, (result, row) -> json.readValue(result.getString(1), RunView.class), owner, runId, after);
    }

    Long earliestEvent(UUID runId) {
        return database.queryForObject("SELECT min(sequence) FROM run_event WHERE run_id = ?", Long.class, runId);
    }

    RunData lockRun(UUID runId) {
        return database.query("""
                SELECT owner_id, project_id, plan_id, expected_revision, kind, payload::text, status, created_at
                FROM run WHERE id = ? FOR UPDATE
                """, (result, row) -> new RunData(runId, result.getString(1), result.getObject(2, UUID.class),
                result.getObject(3, UUID.class), result.getObject(4, Long.class), result.getString(5),
                result.getString(6), result.getString(7), result.getObject(8, OffsetDateTime.class)), runId)
                .stream().findFirst().orElseThrow(JobStore::notFound);
    }

    void changeStatus(RunData run, String status, String message) {
        database.update("UPDATE run SET status = ?, message = ? WHERE id = ?", status, message, run.id());
        if (run.planId() != null) {
            database.update("UPDATE edit_plan SET status = ? WHERE id = ?", status, run.planId());
        }
    }

    Optional<Claim> claim() {
        UUID token = UUID.randomUUID();
        return database.query("""
                WITH ready AS (
                    SELECT j.run_id, j.position FROM job j JOIN run r ON r.id = j.run_id
                    WHERE r.status IN ('QUEUED','RUNNING') AND j.available_at <= now()
                    AND (j.status = 'QUEUED' OR (j.status = 'RUNNING' AND j.lease_until < now()))
                    ORDER BY j.available_at, j.run_id, j.position LIMIT 1 FOR UPDATE OF j SKIP LOCKED
                )
                UPDATE job j SET status = 'RUNNING', lease_token = ?, lease_until = now() + interval '90 seconds',
                    attempts = attempts + 1 FROM ready WHERE j.run_id = ready.run_id AND j.position = ready.position
                RETURNING j.run_id, j.position, j.provider_intent, j.provider_ticket, j.provider_started_at, j.model_usage_id
                """, (result, row) -> new Claim(result.getObject(1, UUID.class), result.getInt(2), token,
                result.getBoolean(3), result.getString(4), result.getObject(5, OffsetDateTime.class),
                result.getObject(6, UUID.class)), token).stream().findFirst();
    }

    boolean owns(Claim claim) {
        return !database.query("""
                SELECT position FROM job WHERE run_id = ? AND position = ? AND lease_token = ? AND status = 'RUNNING'
                FOR UPDATE
                """, (result, row) -> result.getInt(1), claim.runId(), claim.position(), claim.token()).isEmpty();
    }

    <T> T payload(RunData run, Class<T> type) {
        return json.readValue(run.payload(), type);
    }

    PlanStep step(RunData run, int position) {
        if (run.planId() == null) {
            return payload(run, PlanStep.class);
        }
        String value = database.queryForObject("SELECT specification::text FROM plan_step WHERE plan_id = ? AND position = ?",
                String.class, run.planId(), position);
        return json.readValue(value, PlanStep.class);
    }

    JdbcTemplate database() { return database; }

    ObjectMapper json() { return json; }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "RUN_NOT_FOUND", "运行记录不存在");
    }

    static ApiException invalidCursor() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "生成记录游标无效，请从第一页重新查询");
    }

    private GenerationPage.Item generationRow(ResultSet result, int row) throws SQLException {
        List<UUID> assets = json.readValue(result.getString(4), new TypeReference<List<UUID>>() { });
        return new GenerationPage.Item(result.getObject(1, UUID.class), result.getObject(2, OffsetDateTime.class).toInstant(),
                result.getString(3), assets, result.getString(5), result.getInt(6), result.getLong(7),
                result.getString(8), result.getObject(9, Integer.class), result.getObject(10, Integer.class));
    }

    private RunView viewRow(ResultSet result, int row) throws SQLException {
        List<UUID> assets = json.readValue(result.getString(6), new TypeReference<List<UUID>>() { });
        return new RunView(result.getObject(1, UUID.class), result.getString(2), result.getLong(3),
                result.getObject(4, UUID.class), result.getObject(5, UUID.class), assets, result.getString(7),
                result.getInt(8), result.getInt(9), result.getString(10),
                result.getObject(11, Integer.class), result.getObject(12, Integer.class), result.getString(13));
    }

    record Claim(UUID runId, int position, UUID token, boolean providerIntent, String providerTicket,
                 OffsetDateTime providerStartedAt, UUID modelUsageId) { }

    record RunData(UUID id, String owner, UUID projectId, UUID planId, Long expectedRevision, String kind,
                   String payload, String status, OffsetDateTime createdAt) { }
}
