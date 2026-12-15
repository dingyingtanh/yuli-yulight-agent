package com.yuli.yulight.job;

import java.util.List;
import java.util.UUID;

/** 可用于恢复界面和 SSE 订阅的运行快照。 */
public record RunView(UUID runId, String status, long lastEventSequence, UUID projectId, UUID planId,
                      List<UUID> assetIds, String message, int completedSteps, int totalSteps) { }
