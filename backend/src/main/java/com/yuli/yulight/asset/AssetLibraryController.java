package com.yuli.yulight.asset;

import com.yuli.yulight.web.IdempotencyService;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 浏览和管理本人已纳入素材库的图片。写入沿用会话认证和 CSRF 校验。 */
@RestController
@RequestMapping("/api/v1/asset-library")
class AssetLibraryController {
    private final AssetLibrary library;
    private final IdempotencyService idempotency;

    AssetLibraryController(AssetLibrary library, IdempotencyService idempotency) {
        this.library = library;
        this.idempotency = idempotency;
    }

    /** 按显示名搜索，过滤收藏或分类。before 仅能与生成它的账号及筛选条件一起使用。 */
    @GetMapping
    AssetLibrary.Page page(Principal user, @RequestParam(required = false) String query,
                           @RequestParam(required = false) String category,
                           @RequestParam(defaultValue = "false") boolean uncategorized,
                           @RequestParam(defaultValue = "false") boolean favoritesOnly,
                           @RequestParam(required = false) String before) {
        return library.page(user.getName(), query, category, uncategorized, favoritesOnly, before);
    }

    /** 将本人已有素材加入库，name 通常沿用选中图层的名称，已纳入时保留已有元数据。 */
    @PostMapping("/{id}/include")
    AssetLibrary.Entry include(Principal user, @PathVariable UUID id, @RequestBody Include request,
                               @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        return idempotency.execute(owner, "library-include-" + id, key, request, AssetLibrary.Entry.class,
                () -> library.include(owner, id, request.name()));
    }

    /** 更新指定字段，category 为空字符串时清除分类。素材不在本人素材库时返回 404。 */
    @PostMapping("/{id}/metadata")
    AssetLibrary.Entry metadata(Principal user, @PathVariable UUID id, @RequestBody Metadata request,
                                @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        return idempotency.execute(owner, "library-metadata-" + id, key, request, AssetLibrary.Entry.class,
                () -> library.update(owner, id, request.favorite(), request.category()));
    }

    record Include(String name) { }

    record Metadata(Boolean favorite, String category) { }
}
