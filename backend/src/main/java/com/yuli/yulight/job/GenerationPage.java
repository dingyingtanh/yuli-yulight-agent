package com.yuli.yulight.job;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 当前账号的一页文生图记录。还有下一页时，nextCursor 为本页最后一个运行 ID。 */
public record GenerationPage(List<Item> items, UUID nextCursor) {

    /**
     * count 表示请求的候选数量，assetIds 按实际返回顺序排列。
     * model 是提交时的模型标识，width 和 height 是本人第一张候选图的像素尺寸，未知时各字段返回 null。
     */
    public record Item(UUID runId, Instant createdAt, String status, List<UUID> assetIds,
                       String prompt, int count, long lastEventSequence, String model, Integer width, Integer height) { }
}
