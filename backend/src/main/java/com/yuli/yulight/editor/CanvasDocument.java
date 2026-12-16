package com.yuli.yulight.editor;

import java.util.List;

/** 不可变画布快照，图层按从底到顶的顺序排列。 */
public record CanvasDocument(int schemaVersion, int width, int height, List<Layer> layers) {

    /** 新快照使用版本 2，避免只认识版本 1 的程序写回时丢失缩放、不透明度和锁定信息。 */
    public static final int CURRENT_SCHEMA = 2;

    public CanvasDocument {
        layers = List.copyOf(layers);
    }
}
