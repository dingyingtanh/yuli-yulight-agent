package com.yuli.yulight.editor;

import java.util.List;

/** 不可变画布快照，图层按从底到顶的顺序排列。 */
public record CanvasDocument(int schemaVersion, int width, int height, List<Layer> layers) {

    public CanvasDocument {
        layers = List.copyOf(layers);
    }
}
