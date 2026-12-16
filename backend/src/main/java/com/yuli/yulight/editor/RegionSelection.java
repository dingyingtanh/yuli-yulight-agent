package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * 在作品画布上框选的整像素矩形。x、y 为左上角坐标，width、height 为正数，含左上边、不含右下边。
 * 服务端按作品快照校验范围，图层变换和素材尺寸由服务端读取。
 */
public record RegionSelection(int x, int y, int width, int height) {

    void requireInside(CanvasDocument canvas) {
        if (x < 0 || y < 0 || width < 1 || height < 1
                || (long) x + width > canvas.width() || (long) y + height > canvas.height()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SELECTION", "请在画布内框选有效区域");
        }
    }
}
