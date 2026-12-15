package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.provider.ImageProvider;
import com.yuli.yulight.provider.ProviderException;
import com.yuli.yulight.tool.ToolRegistry;
import com.yuli.yulight.web.ApiException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final ExecutorService workers = Executors.newFixedThreadPool(PARALLELISM, Thread.ofPlatform().name("editor-job-", 0).factory());
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("editor-job-renew").factory());
    private final Semaphore slots = new Semaphore(PARALLELISM);

    RunWorker(JobStore store, TransactionTemplate transactions, EditorService editor, AssetService assets,
              ToolRegistry tools, ImageProvider images) {
        this.store = store;
        this.transactions = transactions;
        this.editor = editor;
        this.assets = assets;
        this.tools = tools;
        this.images = images;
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
            if (run.kind().equals("GENERATION")) {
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
                var version = editor.commit(current.owner(), current.projectId(), current.expectedRevision(), document);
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

    private void generate(JobStore.RunData run, JobStore.Claim claim) {
        if (claim.providerIntent() && claim.providerTicket() == null) {
            fail(claim, "NEEDS_RECONCILIATION", "上次模型提交结果未知，可以取消该运行");
            return;
        }
        Instant submissionStarted = (claim.providerStartedAt() == null ? run.createdAt() : claim.providerStartedAt()).toInstant();
        if (claim.providerTicket() != null && Duration.between(submissionStarted, Instant.now()).compareTo(PROVIDER_DEADLINE) >= 0) {
            fail(claim, "NEEDS_RECONCILIATION", "等待模型结果已超时，可以取消该运行");
            return;
        }
        if (!images.safeToRepeatSubmission() && claim.providerTicket() == null
                && !Boolean.TRUE.equals(transactions.execute(transaction -> recordIntent(claim)))) {
            return;
        }
        var request = store.payload(run, RunService.GenerationRequest.class);
        var result = claim.providerTicket() == null
                ? images.submit(request.prompt(), request.count()) : images.poll(claim.providerTicket());
        if (result.images().isEmpty() && result.ticket() != null) {
            schedulePoll(claim, result.ticket(), 5);
            return;
        }
        if (result.images().isEmpty()) {
            fail(claim, "FAILED", "模型没有返回候选图");
            return;
        }
        transactions.executeWithoutResult(transaction -> {
            List<UUID> candidates = result.images().stream().limit(request.count())
                    .map(bytes -> assets.create(run.owner(), bytes).id()).toList();
            var current = active(claim);
            if (current == null) {
                transaction.setRollbackOnly();
                return;
            }
            setOutputs(current.id(), candidates);
            finishJob(claim, "SUCCEEDED");
            store.changeStatus(current, "SUCCEEDED", "候选图已生成");
            store.event(current.owner(), current.id());
        });
    }

    private boolean recordIntent(JobStore.Claim claim) {
        if (active(claim) == null) {
            return false;
        }
        store.database().update("UPDATE job SET provider_intent = true, provider_started_at = now() WHERE run_id = ? AND position = ?",
                claim.runId(), claim.position());
        return true;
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
                        UPDATE job SET provider_intent = false, provider_ticket = NULL, provider_started_at = NULL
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
