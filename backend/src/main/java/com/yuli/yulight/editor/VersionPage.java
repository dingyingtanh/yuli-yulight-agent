package com.yuli.yulight.editor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** 同一作品的一页历史快照。revision 和 currentVersionId 标识读取时的修订和当前快照，末页 nextCursor 为空。 */
public record VersionPage(long revision, UUID currentVersionId, List<Item> items, String nextCursor) {

    /**
     * 旧版快照的 source 为空。Agent 步骤按 runId 分组，stepNumber 从 1 开始。
     * taskBaseVersionId 指向该次任务首步执行前的快照，缺少首步记录时为空。
     */
    public record Item(UUID id, OffsetDateTime createdAt, CanvasDocument document, String source, String toolId,
                       UUID runId, Integer stepNumber, UUID taskBaseVersionId) { }
}
