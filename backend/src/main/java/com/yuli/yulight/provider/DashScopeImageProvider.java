package com.yuli.yulight.provider;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 通过百炼异步提交、查询万相生成任务，并下载受控图片响应。 */
@Component
@ConditionalOnProperty(name = "yulight.provider.type", havingValue = "dashscope")
public final class DashScopeImageProvider implements ImageProvider {

    private static final String GENERATION_PATH = "/api/v1/services/aigc/image-generation/generation";
    private static final String TASK_PATH = "/api/v1/tasks/";
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 15 * 1024 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);

    private final JsonMapper json;
    private final HttpClient client;
    private final URI origin;
    private final String apiKey;
    private final String model;

    /** 创建指定地域的百炼图片客户端，拒绝空密钥和非百炼地址。 */
    public DashScopeImageProvider(JsonMapper json,
                                  @Value("${yulight.provider.api-key:${DASHSCOPE_API_KEY:}}") String apiKey,
                                  @Value("${yulight.provider.base-url:https://dashscope.aliyuncs.com}") String baseUrl,
                                  @Value("${yulight.provider.image-model:wan2.7-image}") String model) {
        if (apiKey.isBlank()) {
            throw new IllegalStateException("使用百炼时必须配置 DASHSCOPE_API_KEY");
        }
        this.json = json;
        this.apiKey = apiKey;
        this.origin = DashScopeProtocol.apiOrigin(baseUrl);
        this.model = model;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** 返回发送给百炼的万相模型标识。 */
    @Override
    public String modelName() {
        return model;
    }

    @Override
    public GenerationResult submit(String prompt, int count) {
        if (prompt == null || prompt.isBlank() || prompt.codePointCount(0, prompt.length()) > 5000
                || count < 1 || count > 4) {
            throw new IllegalArgumentException("请提供不超过 5000 字的提示词并生成 1 至 4 张图片");
        }
        var message = Map.of("role", "user", "content", List.of(Map.of("text", prompt)));
        var payload = Map.of("model", model, "input", Map.of("messages", List.of(message)), "parameters",
                Map.of("size", "1K", "n", count, "watermark", false, "thinking_mode", false));
        return submitPayload(payload);
    }

    /** 仅允许经 apiOrigin 校验的北京地域地址与指定万相模型接收完整图层。 */
    @Override
    public boolean supportsRegion() {
        String host = origin.getHost().toLowerCase(Locale.ROOT);
        return WanRegionRequest.MODEL.equals(model) && (host.equals("dashscope.aliyuncs.com")
                || host.endsWith(".cn-beijing.maas.aliyuncs.com"));
    }

    /** 按已确认的原图像素选框申请单张候选。模型或地域不符时在编码图片前拒绝提交。 */
    @Override
    public GenerationResult submitRegion(BufferedImage source, int[] box, String prompt) {
        if (!supportsRegion()) {
            throw new ProviderException("框选重绘仅支持北京地域的 wan2.7-image", false);
        }
        return submitPayload(WanRegionRequest.build(source, box, prompt));
    }

    private GenerationResult submitPayload(Map<String, ?> payload) {
        HttpRequest request = apiRequest(GENERATION_PATH).header("Content-Type", "application/json")
                .header("X-DashScope-Async", "enable")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload))).build();
        JsonNode output = readEnvelope(request, true).path("output");
        String ticket = DashScopeProtocol.ticket(output.path("task_id").asString(null), true);
        return new GenerationResult(ticket, List.of());
    }

    @Override
    public GenerationResult poll(String ticket) {
        String validTicket = DashScopeProtocol.ticket(ticket, false);
        JsonNode envelope = readEnvelope(apiRequest(TASK_PATH + validTicket).GET().build(), false);
        JsonNode output = envelope.path("output");
        return switch (output.path("task_status").asString("UNKNOWN")) {
            case "PENDING", "RUNNING" -> new GenerationResult(validTicket, List.of());
            case "SUCCEEDED" -> completed(validTicket, output, envelope.path("usage").path("image_count"));
            case "FAILED", "CANCELED" -> throw new ProviderException("百炼未能完成生图任务", false, true);
            default -> throw new ProviderException("百炼无法确认生图任务状态", true);
        };
    }

    private GenerationResult completed(String ticket, JsonNode output, JsonNode imageCount) {
        List<byte[]> images = new ArrayList<>();
        for (URI image : DashScopeProtocol.imageUris(output)) {
            HttpRequest request = HttpRequest.newBuilder(image).timeout(REQUEST_TIMEOUT)
                    .header("Accept", "image/png").GET().build();
            HttpResponse<byte[]> response = send(request, MAX_IMAGE_BYTES, false);
            if (response.statusCode() != 200 || !pngSignature(response.body())) {
                throw new ProviderException("百炼返回的候选素材并非有效的 PNG 图片", false);
            }
            images.add(response.body());
        }
        Integer reported = imageCount.isIntegralNumber() && imageCount.canConvertToInt() && imageCount.asInt() >= 0
                ? imageCount.asInt() : null;
        return new GenerationResult(ticket, images, reported);
    }

    private HttpRequest.Builder apiRequest(String path) {
        return HttpRequest.newBuilder(origin.resolve(path)).timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey);
    }

    private JsonNode readEnvelope(HttpRequest request, boolean submission) {
        HttpResponse<byte[]> response = send(request, MAX_JSON_BYTES, submission);
        int status = response.statusCode();
        if (status == 401) {
            throw new ProviderException("百炼鉴权失败，请检查 DASHSCOPE_API_KEY 是否有效，并确认地域和服务地址匹配", false);
        }
        if (status < 200 || status >= 300) {
            boolean unknown = submission && (status == 408 || status >= 500);
            throw new ProviderException("百炼请求失败（HTTP " + status + "）", unknown);
        }
        try {
            JsonNode envelope = json.readTree(response.body());
            if (envelope == null || !envelope.path("output").isObject()) {
                throw new ProviderException("百炼未返回有效的任务结果", submission);
            }
            return envelope;
        } catch (JacksonException exception) {
            throw new ProviderException("百炼任务响应无法解析", submission);
        }
    }

    private HttpResponse<byte[]> send(HttpRequest request, int maxBytes, boolean submission) {
        var future = client.sendAsync(request, info -> new BoundedResponseBody(maxBytes));
        try {
            return future.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderException("百炼请求被中断", submission);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new ProviderException("百炼请求超时，请核对任务状态", submission);
        } catch (ExecutionException exception) {
            throw new ProviderException("无法获取百炼响应，请核对任务状态", submission);
        }
    }

    private static boolean pngSignature(byte[] bytes) {
        return bytes.length >= 8 && bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N'
                && bytes[3] == 'G' && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10;
    }
}
