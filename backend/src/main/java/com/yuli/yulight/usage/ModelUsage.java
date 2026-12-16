package com.yuli.yulight.usage;

import com.yuli.yulight.web.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** 用入队单位做额度判断，单独记录已提交尝试和从供应商响应得到的计量。 */
@Service
public class ModelUsage {
    /** 三类在后台队列或同步调用中独立计量的操作。 */
    public enum Kind { GENERATION, PLAN, REGION_CLOUD }

    private final JdbcTemplate jdbc;
    private final boolean enforced;
    private final int generationDailyLimit;
    private final int planDailyLimit;
    private final boolean mockProvider;
    private final BigDecimal imageRate;
    private final BigDecimal regionRate;
    private final BigDecimal planInputRate;
    private final BigDecimal planOutputRate;

    ModelUsage(JdbcTemplate jdbc,
               @Value("${yulight.provider.type:dashscope}") String providerType,
               @Value("${yulight.usage.model-enforced:${YULIGHT_USAGE_MODEL_ENFORCED:false}}") boolean enforced,
               @Value("${yulight.usage.generation-daily-limit:${YULIGHT_USAGE_GENERATION_DAILY_LIMIT:20}}") int generationDailyLimit,
               @Value("${yulight.usage.plan-daily-limit:${YULIGHT_USAGE_PLAN_DAILY_LIMIT:30}}") int planDailyLimit,
               @Value("${yulight.usage.image-cost-cny:${YULIGHT_USAGE_IMAGE_COST_CNY:}}") String imageRate,
               @Value("${yulight.usage.region-cost-cny:${YULIGHT_USAGE_REGION_COST_CNY:}}") String regionRate,
               @Value("${yulight.usage.plan-input-cost-cny-per-million:${YULIGHT_USAGE_PLAN_INPUT_COST_CNY_PER_MILLION:}}") String planInputRate,
               @Value("${yulight.usage.plan-output-cost-cny-per-million:${YULIGHT_USAGE_PLAN_OUTPUT_COST_CNY_PER_MILLION:}}") String planOutputRate) {
        if (generationDailyLimit < 0 || planDailyLimit < 0) {
            throw new IllegalArgumentException("模型每日额度必须为非负整数");
        }
        this.jdbc = jdbc;
        this.enforced = enforced;
        this.generationDailyLimit = generationDailyLimit;
        this.planDailyLimit = planDailyLimit;
        this.mockProvider = "mock".equals(providerType);
        this.imageRate = rate(imageRate);
        this.regionRate = rate(regionRate);
        this.planInputRate = rate(planInputRate);
        this.planOutputRate = rate(planOutputRate);
    }

    /** 在新建任务或显式重投的同一事务中登记。文生图超额返回 429，框选额度由框选入口判断。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void queue(String owner, Kind kind, int units, UUID runId) {
        requireImage(kind, units);
        lockAccount(owner);
        LocalDate day = today();
        checkLimit(owner, kind, units, day);
        insertQueued(owner, kind, units, runId, day);
    }

    /** 与工作者写入提交意图共用事务。旧的无记录任务在首次发送时补记。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID startImage(String owner, Kind kind, int units, UUID runId, String model) {
        requireImage(kind, units);
        UUID id = findImage(runId);
        if (id == null) {
            lockAccount(owner);
            LocalDate day = today();
            checkLimit(owner, kind, units, day);
            id = insertQueued(owner, kind, units, runId, day);
        }
        BigDecimal price = mockProvider ? BigDecimal.ZERO : (kind == Kind.REGION_CLOUD ? regionRate : imageRate);
        jdbc.update("""
                UPDATE model_usage SET status = 'SUBMITTED', model = ?, image_rate = ?, mock_provider = ?
                WHERE id = ? AND status = 'QUEUED'
                """, model, price, mockProvider, id);
        return id;
    }

    private UUID findImage(UUID runId) {
        return jdbc.query("""
                SELECT id FROM model_usage WHERE run_id = ?
                ORDER BY attempt_order DESC LIMIT 1
                """, (row, i) -> row.getObject(1, UUID.class), runId).stream().findFirst().orElse(null);
    }

    /** 记下成功响应的图片数量和费用估算，即使后续作品或素材保存失败也保留该次计量。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finishImage(UUID usageId, Integer generatedCount) {
        if (usageId == null) return;
        Integer count = nonnegative(generatedCount);
        jdbc.update("""
                UPDATE model_usage SET status = 'COMPLETED', image_count = ?,
                    estimated_cost_cny = CASE WHEN mock_provider THEN 0 ELSE image_rate * CAST(? AS integer) END
                WHERE id = ? AND status = 'SUBMITTED' AND kind <> 'PLAN'
                """, count, count, usageId);
    }

    /** 在规划请求发出前独立提交记录。超额返回 429，同一项目的同键已尝试请求返回 409。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UUID beginPlan(String owner, UUID projectId, String key, String model) {
        lockAccount(owner);
        String requestKey = key == null || key.isBlank() ? null : key;
        if (requestKey != null && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM model_usage
                    WHERE owner_id = ? AND project_id = ? AND request_key = ? AND kind = 'PLAN')
                """, Boolean.class, owner, projectId, requestKey))) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_ALREADY_SUBMITTED", "这次规划已提交，请核对结果后再发起新请求");
        }
        LocalDate day = today();
        checkLimit(owner, Kind.PLAN, 1, day);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO model_usage(id, owner_id, kind, usage_date, units, project_id, request_key,
                                        status, model, input_rate, output_rate, mock_provider)
                VALUES (?, ?, 'PLAN', ?, 1, ?, ?, 'SUBMITTED', ?, ?, ?, ?)
                """, id, owner, day, projectId, requestKey, model,
                mockProvider ? BigDecimal.ZERO : planInputRate, mockProvider ? BigDecimal.ZERO : planOutputRate, mockProvider);
        return id;
    }

    /** 规划模型响应的 token 用量在解析计划前写入。缺少供应商用量或费率时保留未知金额。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finishPlan(UUID id, Integer input, Integer output) {
        Integer prompt = nonnegative(input);
        Integer completion = nonnegative(output);
        jdbc.update("""
                UPDATE model_usage SET status = 'COMPLETED', prompt_tokens = ?, completion_tokens = ?,
                    estimated_cost_cny = CASE WHEN mock_provider THEN 0
                        ELSE (input_rate * CAST(? AS integer) + output_rate * CAST(? AS integer)) / 1000000::numeric END
                WHERE id = ? AND status = 'SUBMITTED' AND kind = 'PLAN'
                """, prompt, completion, prompt, completion, id);
    }

    /** 汇总指定账号。调用方须确认该账号是当前登录账号，或已授权查看汇总的对象。金额单位为人民币。 */
    @Transactional(readOnly = true)
    public Summary summary(String owner) {
        LocalDate day = today();
        long regionToday = jdbc.queryForObject("""
                SELECT count(*) FROM run WHERE owner_id = ? AND kind = 'REGION_CLOUD'
                    AND created_at >= CAST(? AS date)::timestamp AT TIME ZONE 'Asia/Shanghai'
                """, Long.class, owner, day);
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(units) FILTER(WHERE usage_date = ? AND kind = 'GENERATION'), 0) AS generation_today,
                       COALESCE(sum(units) FILTER(WHERE usage_date = ? AND kind = 'PLAN'), 0) AS plan_today,
                       COALESCE(sum(image_count), 0) AS image_count,
                       COALESCE(sum(prompt_tokens), 0) AS prompt_tokens,
                       COALESCE(sum(completion_tokens), 0) AS completion_tokens,
                       COALESCE(sum(estimated_cost_cny), 0) AS estimated_cost,
                       count(*) FILTER(WHERE status = 'SUBMITTED') AS pending,
                       count(*) FILTER(WHERE status = 'COMPLETED' AND estimated_cost_cny IS NULL) AS unpriced
                FROM model_usage WHERE owner_id = ? AND usage_date BETWEEN ? AND ?
                """, (row, index) -> new Summary(enforced, row.getLong("generation_today"), generationDailyLimit,
                row.getLong("plan_today"), planDailyLimit, regionToday, row.getLong("image_count"),
                row.getLong("prompt_tokens"), row.getLong("completion_tokens"), row.getBigDecimal("estimated_cost"),
                row.getLong("pending"), row.getLong("unpriced")), day, day, owner, day.minusDays(29), day);
    }

    /** 今日为北京时间自然日，近 30 天包含今日。待核对为已记提交意图但尚无可用结果的尝试。 */
    public record Summary(boolean enforced, long generationToday, int generationDailyLimit, long planToday,
                          int planDailyLimit, long regionToday, long imageCount30Days, long promptTokens30Days,
                          long completionTokens30Days, BigDecimal estimatedCost30Days, long pending30Days,
                          long unpriced30Days) { }

    private UUID insertQueued(String owner, Kind kind, int units, UUID runId, LocalDate day) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO model_usage(id, owner_id, kind, usage_date, units, run_id, status)
                VALUES (?, ?, ?, ?, ?, ?, 'QUEUED')
                """, id, owner, kind.name(), day, units, runId);
        return id;
    }

    private void checkLimit(String owner, Kind kind, int units, LocalDate day) {
        if (!enforced || kind == Kind.REGION_CLOUD) return;
        long used = jdbc.queryForObject("""
                SELECT COALESCE(sum(units), 0) FROM model_usage WHERE owner_id = ? AND kind = ? AND usage_date = ?
                """, Long.class, owner, kind.name(), day);
        int limit = kind == Kind.GENERATION ? generationDailyLimit : planDailyLimit;
        if (used + units > limit) {
            String operation = kind == Kind.GENERATION ? "文生图" : "修图规划";
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "MODEL_QUOTA_EXCEEDED", "今日" + operation + "额度不足，北京时间零点重置");
        }
    }

    private void lockAccount(String owner) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (row, index) -> true, "model-usage:" + owner);
    }

    private LocalDate today() {
        return jdbc.queryForObject("SELECT (clock_timestamp() AT TIME ZONE 'Asia/Shanghai')::date", LocalDate.class);
    }

    private static void requireImage(Kind kind, int units) {
        if (kind == null || kind == Kind.PLAN || units < 1 || units > (kind == Kind.REGION_CLOUD ? 1 : 4)) {
            throw new IllegalArgumentException("图片尝试类型或张数无效");
        }
    }

    private static Integer nonnegative(Integer value) {
        return value == null || value < 0 ? null : value;
    }

    private static BigDecimal rate(String configured) {
        if (configured.isBlank()) return null;
        BigDecimal value = new BigDecimal(configured.strip());
        if (value.signum() < 0 || value.scale() < 0 || value.scale() > 12 || value.precision() > 24) {
            throw new IllegalArgumentException("模型费率必须为非负金额，最多保留 12 位小数");
        }
        return value;
    }
}
