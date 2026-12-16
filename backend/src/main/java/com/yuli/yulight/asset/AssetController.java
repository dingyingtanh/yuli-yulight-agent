package com.yuli.yulight.asset;

import com.yuli.yulight.web.ApiException;
import com.yuli.yulight.web.IdempotencyService;
import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 提供同源图片上传和鉴权读取。 */
@RestController
@RequestMapping("/api/v1/assets")
class AssetController {

    private final AssetService assets;
    private final IdempotencyService idempotency;

    AssetController(AssetService assets, IdempotencyService idempotency) {
        this.assets = assets;
        this.idempotency = idempotency;
    }

    /** 从 file 表单字段读取图片，返回素材元数据和同源访问地址。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<AssetView> upload(Principal user, @RequestPart("file") MultipartFile file,
                                    @RequestHeader(name = "Idempotency-Key", required = false) String key)
            throws IOException {
        if (file.getSize() > AssetImageCodec.MAX_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "IMAGE_TOO_LARGE", "图片大小不得超过 16 MB");
        }
        byte[] bytes = file.getBytes();
        String owner = user.getName();
        AssetView asset = idempotency.execute(owner, "assets", key, AssetService.checksum(bytes), AssetView.class,
                () -> assets.createUploaded(owner, bytes, file.getOriginalFilename()));
        return ResponseEntity.created(URI.create(asset.contentUrl())).body(asset);
    }

    /** 读取当前用户持有的素材内容，可直接用于画布渲染。 */
    @GetMapping("/{assetId}/content")
    ResponseEntity<byte[]> read(Principal user, @PathVariable UUID assetId) {
        String owner = user.getName();
        AssetView asset = assets.get(owner, assetId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(asset.contentType()))
                .cacheControl(CacheControl.noStore())
                .body(assets.read(owner, assetId));
    }
}
