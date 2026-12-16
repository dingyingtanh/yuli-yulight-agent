package com.yuli.yulight.job;

import java.util.List;
import java.util.UUID;

/**
 * 当前账号可用于恢复界面和 SSE 订阅的运行快照。
 * kind 区分候选生成与画布编辑。旧事件可缺少类型、模型标识及首张候选图的像素宽高。
 */
public record RunView(UUID runId, String status, long lastEventSequence, UUID projectId, UUID planId,
                      List<UUID> assetIds, String message, int completedSteps, int totalSteps,
                      String model, Integer width, Integer height, String kind) { }
