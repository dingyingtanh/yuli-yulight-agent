package com.yuli.yulight.provider;

import java.util.List;
import java.util.Objects;

/** 描述生图响应。图片列表为空表示已受理，调用方需要保留票据并查询。 */
public record GenerationResult(String ticket, List<byte[]> images, Integer generatedCount) {

    /** 供应商没有返回独立的图片用量时，调用方可以用成功下载的图片数估算。 */
    public GenerationResult(String ticket, List<byte[]> images) {
        this(ticket, images, null);
    }

    /** 校验生图响应包含票据或至少一张图片。 */
    public GenerationResult {
        images = List.copyOf(Objects.requireNonNull(images, "图片列表不能为空"));
        if (images.isEmpty() && (ticket == null || ticket.isBlank())) {
            throw new IllegalArgumentException("未完成的生图结果必须提供任务票据");
        }
        if (generatedCount != null && generatedCount < 0) {
            throw new IllegalArgumentException("用量图片数不能为负数");
        }
    }
}
