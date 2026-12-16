package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;

import java.util.UUID;

/** 在指定修订上消除或替换画布像素选区。默认本地处理，cloud 与 confirmed 同为真才允许申请外发。 */
public record RegionEdit(UUID layerId, long baseRevision, RegionSelection rect, String operation,
                         UUID replacementAssetId, Boolean cloud, Boolean confirmed, String prompt) {

    /** 未提供云端选项的本地请求不产生外发授权。 */
    public RegionEdit {
        cloud = Boolean.TRUE.equals(cloud);
        confirmed = Boolean.TRUE.equals(confirmed);
    }

    Layer target(CanvasDocument canvas) {
        if (rect == null || layerId == null) {
            throw invalid("INVALID_SELECTION", "请选择要编辑的图层和范围");
        }
        rect.requireInside(canvas);
        var layer = canvas.layers().stream().filter(value -> value.id().equals(layerId)).findFirst()
                .orElseThrow(() -> invalid("LAYER_NOT_FOUND", "目标图层已不存在"));
        if (layer.locked()) throw invalid("LAYER_LOCKED", "请先解锁图层");
        if (!layer.visible() || layer.opacity() == 0) {
            throw invalid("LAYER_NOT_VISIBLE", "请选择可见且不透明度大于零的图层");
        }
        return layer;
    }

    void validate() {
        if (!"ERASE".equals(operation) && !"REPLACE".equals(operation)) {
            throw invalid("INVALID_REGION_EDIT", "请选择消除或替换");
        }
        if (cloud) {
            if (replacementAssetId != null || ("REPLACE".equals(operation) && (prompt == null || prompt.isBlank()))
                    || (prompt != null && prompt.codePointCount(0, prompt.length()) > 2000)) {
                throw invalid("INVALID_REGION_EDIT", "云端替换需要 1 至 2000 字的指令，不能附带其他素材");
            }
        } else if ("REPLACE".equals(operation) != (replacementAssetId != null) || confirmed || prompt != null) {
            throw invalid("INVALID_REGION_EDIT", "仅图片替换需要指定一张已有图片");
        }
    }

    /** 返回确认过的编辑指令。消除操作允许使用界面明示的默认指令。 */
    public String instruction() {
        return prompt == null || prompt.isBlank() ? "移除框选区域内的物体，用周围背景自然填补，保持框外内容不变。" : prompt.strip();
    }

    static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }
}
