package com.yuli.yulight.usage;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.web.ApiException;
import java.security.Principal;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 账号自查和授权管理员的汇总入口。汇总只返回用量，不提供其他账号的作品或素材访问权限。 */
@RestController
@RequestMapping("/api/v1/usage")
@DependsOn("accounts")
class UsageController {
    private static final int PAGE_SIZE = 20;
    private final JdbcTemplate database;
    private final AssetService assets;
    private final ModelUsage models;
    private final Set<String> administrators;

    UsageController(JdbcTemplate database, AssetService assets, ModelUsage models,
                    @Value("${yulight.usage.admins:${YULIGHT_USAGE_ADMINS:}}") String administrators) {
        this.database = database;
        this.assets = assets;
        this.models = models;
        this.administrators = Arrays.stream(administrators.split(","))
                .map(String::strip).filter(name -> !name.isEmpty()).collect(Collectors.toUnmodifiableSet());
        for (String name : this.administrators) {
            if (!Boolean.TRUE.equals(database.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM editor_account
                        WHERE username = ? AND login_key IS NOT NULL AND password_hash IS NOT NULL)
                    """, Boolean.class, name))) {
                throw new IllegalStateException("用量管理员必须是已启用的账号，请核对 YULIGHT_USAGE_ADMINS");
            }
        }
    }

    /** 返回会话本人用量及该账号的管理入口可见性。 */
    @GetMapping
    Self self(Principal principal) {
        String owner = principal.getName();
        return new Self(owner, administrators.contains(owner), models.summary(owner), assets.storageUsage(owner));
    }

    /** 只有配置中显式指定的管理员能分页查看账号汇总。游标取自上一页。 */
    @GetMapping("/admin/accounts")
    Page accounts(Principal principal, @RequestParam(required = false) String before) {
        requireAdministrator(principal);
        if (before != null && (before.isBlank() || before.length() > 320
                || before.codePoints().anyMatch(Character::isISOControl))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "账号游标无效，请刷新用量页面");
        }
        String prefix = "SELECT username FROM editor_account";
        String suffix = " ORDER BY username COLLATE \"C\" LIMIT ?";
        List<String> accounts = before == null
                ? database.queryForList(prefix + suffix, String.class, PAGE_SIZE + 1)
                : database.queryForList(prefix + " WHERE username COLLATE \"C\" > ?" + suffix,
                        String.class, before, PAGE_SIZE + 1);
        var items = accounts.stream().limit(PAGE_SIZE).map(owner ->
                new Account(owner, models.summary(owner), assets.storageUsage(owner))).toList();
        return new Page(items, accounts.size() > PAGE_SIZE ? accounts.get(PAGE_SIZE - 1) : null);
    }

    /** 为选定账号读取一批历史对象的字节数。沿用会话、CSRF 和管理员名单校验。 */
    @PostMapping("/admin/storage-inventory")
    AssetService.Inventory inventory(Principal principal, @RequestBody InventoryRequest request) {
        requireAdministrator(principal);
        if (request.owner() == null || request.owner().isBlank() || request.owner().length() > 320
                || request.owner().codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ACCOUNT", "请选择要盘点的账号");
        }
        if (!Boolean.TRUE.equals(database.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM editor_account WHERE username = ?)", Boolean.class, request.owner()))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "账号不存在");
        }
        return assets.pageInventory(request.owner(), request.after());
    }

    private void requireAdministrator(Principal principal) {
        if (!administrators.contains(principal.getName())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "USAGE_ADMIN_REQUIRED", "没有查看全站用量的权限");
        }
    }

    record Self(String owner, boolean admin, ModelUsage.Summary models, AssetService.StorageView storage) { }
    record Account(String owner, ModelUsage.Summary models, AssetService.StorageView storage) { }
    record Page(List<Account> items, String nextCursor) { }
    record InventoryRequest(String owner, UUID after) { }
}
