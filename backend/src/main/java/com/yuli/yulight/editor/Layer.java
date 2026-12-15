package com.yuli.yulight.editor;

import java.util.UUID;

/** 图层的素材引用、画布坐标和可见状态，旋转原点位于图层左上角。 */
public record Layer(UUID id, UUID assetId, String name, double x, double y, double rotation, boolean visible) {
}
