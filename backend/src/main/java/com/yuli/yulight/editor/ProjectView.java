package com.yuli.yulight.editor;

import java.util.UUID;

/** 项目的当前画布、单调递增的并发修订号及历史操作状态。 */
public record ProjectView(UUID id, String title, long revision, CanvasDocument document,
                          boolean canUndo, boolean canRedo) {
}
