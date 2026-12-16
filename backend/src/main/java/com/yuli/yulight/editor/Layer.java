package com.yuli.yulight.editor;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/**
 * 图层的素材引用和显示属性。素材坐标先按两轴分别缩放，再绕左上角旋转，最后平移到画布坐标 (x, y)。
 * opacity 为 0 至 1 的不透明度，locked 表示只允许用户手动解锁。
 */
public record Layer(UUID id, UUID assetId, String name, double x, double y, double rotation, boolean visible,
                    double scaleX, double scaleY, double opacity, boolean locked) {

    /** 以原尺寸、完全不透明、未锁定的状态创建图层，兼容第一版构造方式。 */
    public Layer(UUID id, UUID assetId, String name, double x, double y, double rotation, boolean visible) {
        this(id, assetId, name, x, y, rotation, visible, 1, 1, 1, false);
    }

    // 旧版本没有四个显示属性。必须区分缺省不透明度和用户显式设置的 0。
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    static Layer fromSnapshot(@JsonProperty("id") UUID id, @JsonProperty("assetId") UUID assetId,
                              @JsonProperty("name") String name, @JsonProperty("x") double x,
                              @JsonProperty("y") double y, @JsonProperty("rotation") double rotation,
                              @JsonProperty("visible") boolean visible, @JsonProperty("scaleX") Double scaleX,
                              @JsonProperty("scaleY") Double scaleY, @JsonProperty("opacity") Double opacity,
                              @JsonProperty("locked") Boolean locked) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX == null ? 1 : scaleX,
                scaleY == null ? 1 : scaleY, opacity == null ? 1 : opacity, Boolean.TRUE.equals(locked));
    }

    /** 用新的绝对坐标、角度和缩放替换图层变换，保留素材和显示属性。 */
    public Layer transformed(double x, double y, double rotation, double scaleX, double scaleY) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX, scaleY, opacity, locked);
    }

    /** 为裁剪或调色后的素材指定新原点，其余图层属性保持不变。 */
    public Layer withAsset(UUID assetId, double x, double y) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX, scaleY, opacity, locked);
    }

    /** 使用指定标识和名称重命名或复制图层，共用原素材。 */
    public Layer withIdentity(UUID id, String name) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX, scaleY, opacity, locked);
    }

    /** 仅切换图层的可见性。 */
    public Layer withVisibility(boolean visible) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX, scaleY, opacity, locked);
    }

    /** 仅修改图层不透明度。 */
    public Layer withOpacity(double opacity) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX, scaleY, opacity, locked);
    }

    /** 仅修改图层锁定状态。 */
    public Layer withLock(boolean locked) {
        return new Layer(id, assetId, name, x, y, rotation, visible, scaleX, scaleY, opacity, locked);
    }
}
