package com.yuli.yulight.job;

import com.yuli.yulight.web.ApiException;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Component
class RunEvents {

    private final JobStore store;
    private final ScheduledExecutorService publisher = Executors.newScheduledThreadPool(4,
            Thread.ofPlatform().name("editor-event-", 0).factory());
    private final Semaphore capacity = new Semaphore(64);

    RunEvents(JobStore store) {
        this.store = store;
    }

    SseEmitter subscribe(String owner, UUID runId, long after, String lastEventId) {
        store.view(owner, runId);
        long cursor = chooseCursor(after, lastEventId);
        if (!capacity.tryAcquire()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "STREAM_LIMIT", "实时连接过多，请稍后重试");
        }
        var emitter = new SseEmitter(120_000L);
        var stream = new Stream(owner, runId, cursor, emitter);
        emitter.onCompletion(stream::release);
        emitter.onError(error -> stream.release());
        emitter.onTimeout(stream::finish);
        stream.timer.set(publisher.scheduleWithFixedDelay(stream::publish, 30, 700, TimeUnit.MILLISECONDS));
        if (stream.closed.get()) {
            stream.timer.get().cancel(false);
        }
        return emitter;
    }

    private long chooseCursor(long after, String lastEventId) {
        try {
            long cursor = lastEventId == null || lastEventId.isBlank() ? after : Long.parseLong(lastEventId);
            if (cursor >= 0) {
                return cursor;
            }
        } catch (NumberFormatException ignored) {
            // 返回固定错误，不回显来自客户端的游标内容。
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EVENT_CURSOR", "进度游标无效");
    }

    @PreDestroy
    void stop() {
        publisher.shutdownNow();
    }

    private final class Stream {
        private final String owner;
        private final UUID runId;
        private final SseEmitter emitter;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicReference<ScheduledFuture<?>> timer = new AtomicReference<>();
        private long readAfter;
        private long lastSent = System.nanoTime();
        private boolean initial = true;

        private Stream(String owner, UUID runId, long readAfter, SseEmitter emitter) {
            this.owner = owner;
            this.runId = runId;
            this.readAfter = readAfter;
            this.emitter = emitter;
        }

        private void publish() {
            if (closed.get()) {
                return;
            }
            try {
                RunView current = store.view(owner, runId);
                if (initial) {
                    initial = false;
                    var earliest = store.earliestEvent(runId);
                    if (readAfter > current.lastEventSequence() || earliest != null && readAfter < earliest - 1) {
                        emitter.send(SseEmitter.event().name("run.reset").data(current));
                        finish();
                        return;
                    }
                    emitter.send(SseEmitter.event().comment("connected"));
                }
                for (RunView event : store.events(owner, runId, readAfter)) {
                    emitter.send(SseEmitter.event().id(Long.toString(event.lastEventSequence()))
                            .name("run.updated").data(event));
                    readAfter = event.lastEventSequence();
                    lastSent = System.nanoTime();
                }
                if (readAfter == current.lastEventSequence() && List.of("SUCCEEDED", "FAILED", "CANCELLED", "CONFLICTED",
                        "NEEDS_RECONCILIATION").contains(current.status())) {
                    finish();
                } else if (System.nanoTime() - lastSent > TimeUnit.SECONDS.toNanos(12)) {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                    lastSent = System.nanoTime();
                }
            } catch (IOException | RuntimeException error) {
                release();
                emitter.completeWithError(error);
            }
        }

        private void finish() {
            release();
            emitter.complete();
        }

        private void release() {
            if (closed.compareAndSet(false, true)) {
                var future = timer.get();
                if (future != null) {
                    future.cancel(false);
                }
                capacity.release();
            }
        }
    }
}
