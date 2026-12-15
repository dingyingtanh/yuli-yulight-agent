package com.yuli.yulight.provider;

import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class DashScopeProtocol {

    private static final Pattern RESULT_HOST = Pattern.compile("dashscope-[a-z0-9-]+\\.oss-[a-z0-9-]+\\.aliyuncs\\.com");
    private static final Pattern API_HOST = Pattern.compile("dashscope(?:-intl)?\\.aliyuncs\\.com"
            + "|[a-z0-9-]+\\.(?:cn-beijing|cn-hongkong|ap-southeast-1|ap-northeast-1|us-east-1|eu-central-1)"
            + "\\.maas\\.aliyuncs\\.com");
    private static final Pattern TASK_ID = Pattern.compile("[A-Za-z0-9-]{1,100}");

    private DashScopeProtocol() {
    }

    static String ticket(String value, boolean outcomeUnknown) {
        if (value == null || !TASK_ID.matcher(value).matches()) {
            throw new ProviderException("百炼未返回有效的任务编号", outcomeUnknown);
        }
        return value;
    }

    static URI apiOrigin(String value) {
        URI uri = validatedUri(value, API_HOST);
        if (!(uri.getPath().isEmpty() || "/".equals(uri.getPath())) || uri.getQuery() != null) {
            throw new ProviderException("请配置百炼 API 根地址", false);
        }
        return uri;
    }

    static URI imageUri(String value) {
        return validatedUri(value, RESULT_HOST);
    }

    static List<URI> imageUris(JsonNode output) {
        List<URI> images = new ArrayList<>();
        for (JsonNode choice : output.path("choices")) {
            for (JsonNode content : choice.path("message").path("content")) {
                JsonNode image = content.get("image");
                if (image != null && image.isString()) {
                    images.add(imageUri(image.asString()));
                }
                if (images.size() > 4) {
                    throw new ProviderException("百炼返回的候选图超出数量限制", false);
                }
            }
        }
        if (images.isEmpty()) {
            throw new ProviderException("百炼未返回图片", false);
        }
        return images;
    }

    private static URI validatedUri(String value, Pattern allowedHosts) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new ProviderException("百炼返回了无效地址", false);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || !allowedHosts.matcher(uri.getHost().toLowerCase(Locale.ROOT)).matches()) {
            throw new ProviderException("百炼地址不在允许的 HTTPS 域名内", false);
        }
        return uri;
    }
}
