package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.RegionEdit;
import com.yuli.yulight.editor.RegionProcessor;
import com.yuli.yulight.provider.GenerationResult;
import com.yuli.yulight.provider.ImageProvider;
import com.yuli.yulight.provider.ProviderException;
import com.yuli.yulight.tool.ToolRegistry;
import com.yuli.yulight.usage.ModelUsage;
import com.yuli.yulight.web.ApiException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.awt.image.BufferedImage;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "yulight.jobs.enabled", havingValue = "true", matchIfMissing = true)
class RunWorker {

    private static final Logger LOG = LoggerFactory.getLogger(RunWorker.class);
    private static final int PARALLELISM = 2;
    private static final Duration PROVIDER_DEADLINE = Duration.ofMinutes(30);

    private final JobStore store;
    private final TransactionTemplate transactions;
    private final EditorService editor;
    private final AssetService assets;
    private final ToolRegistry tools;
    private final ImageProvider images;
    private final RegionProcessor regions;
    private final RegionRuns regionRuns;
    private final ModelUsage usage;
    private final ExecutorService workers = Executors.newFixedThreadPool(PARALLELISM, Thread.ofPlatform().name("editor-job-", 0).factory());
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("editor-job-renew").factory());
    private final Semaphore slots = new Semaphore(PARALLELISM);

    RunWorker(JobStore store, TransactionTemplate transactions, EditorService editor, AssetService assets,
              ToolRegistry tools, ImageProvider images, RegionProcessor regions, RegionRuns regionRuns, ModelUsage usage) {
        this.store = store;
        this.transactions = transactions;
        this.editor = editor;
        this.assets = assets;
        this.tools = tools;
        this.images = images;
        this.regions = regions;
        this.regionRuns = regionRuns;
        this.usage = usage;
    }

    @Scheduled(fixedDelayString = "${yulight.jobs.poll-delay-ms:350}")
    void dispatch() {
        if (!slots.tryAcquire()) {
            return;
        }
        try {
            var claim = store.claim();
            if (claim.isEmpty()) {
                slots.release();
                return;
            }
            workers.execute(() -> {
                try {
                    execute(claim.get());
                } finally {
                    slots.release();
                }
            });
        } catch (RuntimeException exception) {
            slots.release();
            LOG.warn("Job dispatch failed ({})", exception.getClass().getSimpleName());
        }
    }

    private void execute(JobStore.Claim claim) {
        var renewal = heartbeats.scheduleAtFixedRate(() -> renew(claim), 20, 20, TimeUnit.SECONDS);
        try {
            var run = transactions.execute(transaction -> start(claim));
            if (run == null) {
                return;
            }
            if (RegionRuns.isRegion(run.kind())) {
                region(run, claim);
            } else if (run.kind().equals("GENERATION")) {
                generate(run, claim);
            } else {
                edit(run, claim);
            }
        } catch (ProviderException exception) {
            if (exception.outcomeUnknown() && claim.providerTicket() != null) {
                schedulePoll(claim, claim.providerTicket(), 8);
            } else {
                fail(claim, exception.outcomeUnknown() ? "NEEDS_RECONCILIATION" : "FAILED",
                        exception.outcomeUnknown() ? "无法确认外部任务结果，可以取消该运行" : exception.getMessage(),
                        List.of(), !exception.outcomeUnknown() && (claim.providerTicket() == null || exception.terminalFailure()));
            }
        } catch (ApiException exception) {
            if (exception.status().value() == 409) {
                fail(claim, "CONFLICTED", "画布已更新，结果未覆盖当前版本");
            } else {
                fail(claim, "FAILED", exception.getMessage());
            }
        } catch (RuntimeException exception) {
            LOG.warn("Run {} step {} failed ({})", claim.runId(), claim.position(), exception.getClass().getSimpleName());
            fail(claim, "FAILED", "任务处理失败，可以重试");
        } finally {
            renewal.cancel(false);
        }
    }

    private JobStore.RunData start(JobStore.Claim claim) {
        var run = active(claim);
        if (run == null) {
            return null;
        }
        if (run.status().equals("QUEUED")) {
            store.changeStatus(run, "RUNNING", null);
            store.event(run.owner(), run.id());
        }
        if (run.planId() != null) {
            store.database().update("UPDATE plan_step SET status = 'RUNNING' WHERE plan_id = ? AND position = ?",
                    run.planId(), claim.position());
        }
        return run;
    }

    private void edit(JobStore.RunData run, JobStore.Claim claim) {
        var project = editor.get(run.owner(), run.projectId());
        if (!Long.valueOf(project.revision()).equals(run.expectedRevision())) {
            throw RunService.revisionConflict(project.revision());
        }
        var step = store.step(run, claim.position());
        if (run.planId() != null) {
            tools.requirePlanTool(step.toolId());
        }
        CanvasDocument document = tools.execute(run.owner(), project, step.layerId(), step.toolId(), step.params());
        var before = project.document().layers().stream().filter(layer -> layer.id().equals(step.layerId())).findFirst();
        List<UUID> outputs = document.layers().stream().filter(layer -> layer.id().equals(step.layerId()))
                .map(layer -> layer.assetId()).filter(id -> before.isEmpty() || !id.equals(before.get().assetId())).toList();
        try {
            transactions.executeWithoutResult(transaction -> {
                var current = active(claim);
                if (current == null) {
                    return;
                }
                var version = editor.commitStep(current.owner(), current.projectId(), current.expectedRevision(), document,
                        step.toolId(), current.planId() == null ? null : current.id(), claim.position() + 1);
                store.database().update("UPDATE run SET expected_revision = ? WHERE id = ?", version.revision(), current.id());
                completeEdit(current, claim, version.revision());
            });
        } catch (ApiException exception) {
            if (exception.status().value() != 409) {
                throw exception;
            }
            fail(claim, "CONFLICTED", "画布已更新，结果未覆盖当前版本", outputs);
        }
    }

    private void completeEdit(JobStore.RunData run, JobStore.Claim claim, long revision) {
        finishJob(claim, "SUCCEEDED");
        if (run.planId() == null) {
            store.changeStatus(run, "SUCCEEDED", "编辑已保存");
        } else {
            store.database().update("UPDATE plan_step SET status = 'SUCCEEDED', output_version = ? WHERE plan_id = ? AND position = ?",
                    revision, run.planId(), claim.position());
            Boolean hasNext = store.database().queryForObject("SELECT EXISTS(SELECT 1 FROM plan_step WHERE plan_id = ? AND position = ?)",
                    Boolean.class, run.planId(), claim.position() + 1);
            if (Boolean.TRUE.equals(hasNext)) {
                store.queue(run.id(), claim.position() + 1);
            } else {
                store.changeStatus(run, "SUCCEEDED", "编辑计划已完成");
            }
        }
        store.event(run.owner(), run.id());
    }

    private void region(JobStore.RunData run, JobStore.Claim claim) {
        var request = store.payload(run, RegionEdit.class);
        RegionProcessor.Prepared input;
        BufferedImage output;
        if (RegionRuns.CLOUD.equals(run.kind())) {
            if (!canContactProvider(run, claim)) return;
            // 重启后重新核对开关与供应商，禁止把本地任务改送云端。
            regionRuns.requireCloud(request);
            GenerationResult result;
            UUID usageId;
            if (claim.providerTicket() == null) {
                assets.requireRoom(run.owner());
                input = regions.prepare(run.owner(), run.projectId(), request);
                usageId = transactions.execute(transaction -> {
                    if (active(claim) == null) return null;
                    editor.lockAtRevision(run.owner(), run.projectId(), request.baseRevision());
                    return prepareSubmission(claim, ModelUsage.Kind.REGION_CLOUD, 1);
                });
                if (usageId == null) return;
                result = input.submit(images);
            } else {
                usageId = claim.modelUsageId();
                result = pollExisting(claim);
                if (result == null) return;
                input = null;
            }
            if (result.images().isEmpty()) {
                String ticket = claim.providerTicket() == null ? result.ticket() : claim.providerTicket();
                if (ticket == null || ticket.isBlank()) {
                    fail(claim, "NEEDS_RECONCILIATION", "未收到有效的云端任务编号，请核对百炼记录");
                    return;
                }
                schedulePoll(claim, ticket, 5);
                return;
            }
            recordImageUsage(usageId, result);
            if (result.images().size() != 1) {
                fail(claim, "FAILED", "框选编辑只能返回一张候选图");
                return;
            }
            if (input == null) input = regions.prepare(run.owner(), run.projectId(), request);
            output = input.composite(result.images().getFirst());
        } else {
            input = regions.prepare(run.owner(), run.projectId(), request);
            output = input.local();
        }
        var prepared = input;
        transactions.executeWithoutResult(transaction -> {
            var current = active(claim);
            if (current == null) return;
            editor.lockAtRevision(run.owner(), run.projectId(), request.baseRevision());
            var id = regions.save(prepared, output);
            setOutputs(current.id(), List.of(id));
            finishJob(claim, "SUCCEEDED");
            store.changeStatus(current, "SUCCEEDED", "候选已生成，选区外像素校验通过");
            store.event(current.owner(), current.id());
        });
    }

    private boolean canContactProvider(JobStore.RunData run, JobStore.Claim claim) {
        if (claim.providerIntent() && claim.providerTicket() == null) {
            fail(claim, "NEEDS_RECONCILIATION", "上次模型提交结果未知，可以取消该运行");
            return false;
        }
        Instant submissionStarted = (claim.providerStartedAt() == null ? run.createdAt() : claim.providerStartedAt()).toInstant();
        if (claim.providerTicket() != null && Duration.between(submissionStarted, Instant.now()).compareTo(PROVIDER_DEADLINE) >= 0) {
            fail(claim, "NEEDS_RECONCILIATION", "等待模型结果已超时，可以取消该运行");
            return false;
        }
        return true;
    }

    private void generate(JobStore.RunData run, JobStore.Claim claim) {
        if (!canContactProvider(run, claim)) return;
        var request = store.payload(run, RunService.GenerationRequest.class);
        UUID usageId;
        GenerationResult result;
        if (claim.providerTicket() == null) {
            assets.requireRoom(run.owner());
            usageId = transactions.execute(transaction -> prepareSubmission(claim, ModelUsage.Kind.GENERATION, request.count()));
            if (usageId == null) return;
            result = images.submit(request.prompt(), request.count());
        } else {
            usageId = claim.modelUsageId();
            result = pollExisting(claim);
            if (result == null) return;
        }
        String ticket = claim.providerTicket() == null ? result.ticket() : claim.providerTicket();
        if (result.images().isEmpty() && ticket != null) {
            schedulePoll(claim, ticket, 5);
            return;
        }
        if (result.images().isEmpty()) {
            fail(claim, "FAILED", "模型没有返回候选图");
            return;
        }
        recordImageUsage(usageId, result);
        transactions.executeWithoutResult(transaction -> {
            var current = active(claim);
            if (current == null) return;
            List<UUID> candidates = result.images().stream().limit(request.count())
                    .map(bytes -> assets.createGenerated(run.owner(), bytes).id()).toList();
            setOutputs(current.id(), candidates);
            finishJob(claim, "SUCCEEDED");
            store.changeStatus(current, "SUCCEEDED", "候选图已生成");
            store.event(current.owner(), current.id());
        });
    }

    private GenerationResult pollExisting(JobStore.Claim claim) {
        try {
            return images.poll(claim.providerTicket());
        } catch (ProviderException exception) {
            // 查询失败后继续使用原任务编号，并沿用供应商查询期限。
            if (exception.terminalFailure()) throw exception;
            schedulePoll(claim, claim.providerTicket(), 8);
            return null;
        }
    }

    private void recordImageUsage(UUID usageId, GenerationResult result) {
        if (usageId == null) return;
        Integer measured = result.generatedCount();
        usage.finishImage(usageId, measured == null ? result.images().size() : measured);
    }

    // 只在提交新请求前记录模型，持票查询时保留原始标识，即使服务已切换模型配置。
    private UUID prepareSubmission(JobStore.Claim claim, ModelUsage.Kind kind, int units) {
        var current = active(claim);
        if (current == null) return null;
        String model = images.modelName();
        UUID usageId = usage.startImage(current.owner(), kind, units, current.id(), model);
        store.database().update("UPDATE run SET generation_model = ? WHERE id = ?", model, claim.runId());
        store.database().update("UPDATE job SET model_usage_id = ? WHERE run_id = ? AND position = ?",
                usageId, claim.runId(), claim.position());
        if (RegionRuns.CLOUD.equals(current.kind()) || !images.safeToRepeatSubmission()) {
            store.database().update("""
                    UPDATE job SET provider_intent = true, provider_started_at = now() WHERE run_id = ? AND position = ?
                    """, claim.runId(), claim.position());
        }
        return usageId;
    }

    private void schedulePoll(JobStore.Claim claim, String ticket, int seconds) {
        transactions.executeWithoutResult(transaction -> {
            if (active(claim) != null) {
                store.database().update("""
                        UPDATE job SET provider_ticket = ?, status = 'QUEUED', lease_token = NULL,
                            lease_until = NULL, available_at = now() + make_interval(secs => ?)
                        WHERE run_id = ? AND position = ?
                        """, ticket, seconds, claim.runId(), claim.position());
            }
        });
    }

    private void fail(JobStore.Claim claim, String status, String message) {
        fail(claim, status, message, List.of());
    }

    private void fail(JobStore.Claim claim, String status, String message, List<UUID> outputs) {
        fail(claim, status, message, outputs, false);
    }

    private void fail(JobStore.Claim claim, String status, String message, List<UUID> outputs, boolean clearProvider) {
        transactions.executeWithoutResult(transaction -> {
            var current = active(claim);
            if (current == null) {
                return;
            }
            if (!outputs.isEmpty()) {
                setOutputs(current.id(), outputs);
            }
            finishJob(claim, status);
            if (clearProvider) {
                store.database().update("""
                        UPDATE job SET provider_intent = false, provider_ticket = NULL, provider_started_at = NULL,
                            model_usage_id = NULL
                        WHERE run_id = ? AND position = ?
                        """, claim.runId(), claim.position());
            }
            if (current.planId() != null) {
                store.database().update("UPDATE plan_step SET status = ? WHERE plan_id = ? AND position = ?",
                        status, current.planId(), claim.position());
            }
            store.changeStatus(current, status, message);
            store.event(current.owner(), current.id());
        });
    }

    private JobStore.RunData active(JobStore.Claim claim) {
        var run = store.lockRun(claim.runId());
        return List.of("QUEUED", "RUNNING").contains(run.status()) && store.owns(claim) ? run : null;
    }

    private void finishJob(JobStore.Claim claim, String status) {
        store.database().update("UPDATE job SET status = ?, lease_token = NULL, lease_until = NULL WHERE run_id = ? AND position = ?",
                status, claim.runId(), claim.position());
    }

    private void setOutputs(UUID runId, List<UUID> outputs) {
        store.database().update("UPDATE run SET asset_ids = CAST(? AS jsonb) WHERE id = ?", store.json().writeValueAsString(outputs), runId);
    }

    private void renew(JobStore.Claim claim) {
        try {
            store.database().update("""
                    UPDATE job SET lease_until = now() + interval '90 seconds'
                    WHERE run_id = ? AND position = ? AND lease_token = ? AND status = 'RUNNING'
                    """, claim.runId(), claim.position(), claim.token());
        } catch (RuntimeException exception) {
            LOG.warn("Could not renew lease for run {}", claim.runId());
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
        heartbeats.shutdownNow();
    }
}
