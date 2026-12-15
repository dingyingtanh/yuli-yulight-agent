package com.yuli.yulight.asset;

import java.util.UUID;

/** 已授权的图片素材及其同源访问地址。 */
public record AssetView(UUID id, String contentType, int width, int height, String contentUrl) {
}
