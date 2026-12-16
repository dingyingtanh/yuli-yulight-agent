package com.yuli.yulight.editor;

import com.yuli.yulight.web.IdempotencyService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 接收用户确认的主体蒙版，只在采纳时写入本人作品。 */
@RestController
class CutoutController {

    private final EditorService editor;
    private final IdempotencyService idempotency;

    CutoutController(EditorService editor, IdempotencyService idempotency) {
        this.editor = editor;
        this.idempotency = idempotency;
    }

    /**
     * 对 baseRevision 中的 layerId 采纳抠图。请求体按原素材行优先排列，每像素一个 0 至 255 的保留值。
     * 背景可省略，或指定 #RRGGBB 纯色、本人图片素材 ID 二者之一。
     * 作品或素材不可访问返回 404，修订变化或任务占用返回 409，蒙版、图层或背景无效返回 422。
     */
    @PostMapping(path = "/api/v1/projects/{projectId}/cutouts", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    ProjectView apply(Principal user, @PathVariable UUID projectId, @RequestParam UUID layerId,
                      @RequestParam long baseRevision, @RequestParam int width, @RequestParam int height,
                      @RequestParam(required = false) String backgroundColor,
                      @RequestParam(required = false) UUID backgroundAssetId,
                      @RequestHeader(name = "Idempotency-Key", required = false) String key,
                      HttpServletRequest request) throws IOException, NoSuchAlgorithmException {
        String owner = user.getName();
        // 先校验归属和未删除状态，即使回放提交结果也不能访问已删除作品。
        editor.get(owner, projectId);
        var cutout = new Cutout(layerId, baseRevision, width, height, backgroundColor, backgroundAssetId);
        int expected = width * height;
        long length = request.getContentLengthLong();
        if (length >= 0 && length != expected) {
            throw Cutout.invalidMask();
        }
        // 分块传输可能没有 Content-Length，最多读取约定像素数再探测一个字节。
        byte[] mask = new byte[expected];
        var body = request.getInputStream();
        if (body.readNBytes(mask, 0, expected) != expected || body.read() != -1) {
            throw Cutout.invalidMask();
        }
        var submission = new Submission(cutout, MessageDigest.getInstance("SHA-256").digest(mask));
        return idempotency.execute(owner, "projects/" + projectId + "/cutouts", key, submission, ProjectView.class,
                () -> editor.applyCutout(owner, projectId, cutout, mask));
    }

    private record Submission(Cutout cutout, byte[] maskHash) { }
}
