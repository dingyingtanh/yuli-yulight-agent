package com.yuli.yulight.asset;

import com.yuli.yulight.web.ApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 保存上传和处理后的素材，所有读取均校验素材归属。 */
@Service
public class AssetService {

    // 与 asset.object_key 的数据库长度限制一致。
    private static final int MAX_OBJECT_KEY_LENGTH = 128;

    private final JdbcTemplate jdbc;
    private final AssetStorage storage;
    private final StorageAccounting accounting;

    AssetService(JdbcTemplate jdbc, AssetStorage storage,
                 @Value("${yulight.usage.storage-enforced:${YULIGHT_USAGE_STORAGE_ENFORCED:false}}") boolean enforced,
                 @Value("${yulight.usage.storage-limit-bytes:${YULIGHT_USAGE_STORAGE_LIMIT_BYTES:1073741824}}") long limitBytes) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.accounting = new StorageAccounting(jdbc, storage, enforced, limitBytes);
    }

    /** 校验实际媒体类型和尺寸，并将图片保存给指定用户。 */
    @Transactional
    public AssetView create(String owner, byte[] bytes) {
        return create(owner, bytes, null, null);
    }

    /** 保存当前用户明确上传的素材并登记来源。原文件名只用于展示和搜索。 */
    @Transactional
    AssetView createUploaded(String owner, byte[] bytes, String filename) {
        return create(owner, bytes, "UPLOAD", originalFilename(filename));
    }

    /** 按普通素材限制保存当前用户的文生图候选，并登记为可跨作品复用的生成素材。 */
    @Transactional
    public AssetView createGenerated(String owner, byte[] bytes) {
        return create(owner, bytes, "GENERATED", null);
    }

    private AssetView create(String owner, byte[] bytes, String source, String originalFilename) {
        AssetImageCodec.DecodedImage decoded;
        try {
            decoded = AssetImageCodec.decode(bytes);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_IMAGE", ex.getMessage());
        }
        BufferedImage image = decoded.image();
        return store(owner, bytes, decoded.contentType(), image.getWidth(), image.getHeight(), source, originalFilename);
    }

    /** 保存由已验证素材生成的 PNG，保留颜色与透明通道。 */
    @Transactional
    public AssetView createProcessed(String owner, BufferedImage image) {
        try {
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "PNG", output)) {
                throw new IllegalStateException("PNG 编码器不可用");
            }
            return store(owner, output.toByteArray(), "image/png", image.getWidth(), image.getHeight(), null, null);
        } catch (IOException ex) {
            throw new UncheckedIOException("写入编辑后图片失败", ex);
        }
    }

    private AssetView store(String owner, byte[] bytes, String mediaType, int width, int height,
                            String source, String originalFilename) {
        UUID id = UUID.randomUUID();
        String fileName = id + ("image/png".equals(mediaType) ? ".png" : ".jpg");
        String key = storage.keyForNewAsset(fileName);
        if (key.codePointCount(0, key.length()) > MAX_OBJECT_KEY_LENGTH) {
            throw new IllegalStateException("素材对象键超过 128 个字符，请缩短存储文件夹路径");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("保存素材需要数据库事务");
        }
        accounting.requireWriteCapacity(owner, bytes.length);
        var view = view(id, mediaType, width, height);
        storage.put(key, bytes, view.contentType());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(key);
                }
            }
        });
        jdbc.update("""
                INSERT INTO asset(id, owner_id, object_key, media_type, width, height, sha256,
                                  library_source, original_filename, byte_size)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, owner, key, view.contentType(), view.width(), view.height(), checksum(bytes),
                source, originalFilename, (long) bytes.length);
        return view;
    }

    /** 汇总指定账号已登记素材。bytes 只合计已测量对象，unknown 为旧素材中尚未知大小的数量。 */
    public StorageView storageUsage(String owner) {
        return accounting.usage(owner);
    }

    /** 盘点指定账号的一页旧素材。after 为上一批返回的游标，失败的对象留在待盘点清单。调用方应先校验管理权限。 */
    public Inventory pageInventory(String owner, UUID after) {
        return accounting.inventory(owner, after);
    }

    /** 付费调用前检查账号是否仍能写入素材。启用额度时，容量不足或有历史对象待盘点会返回 507。 */
    public void requireRoom(String owner) {
        accounting.requireRoom(owner);
    }

    public record StorageView(long bytes, long assets, long unknown, long limitBytes, boolean enforced) {
    }

    public record Inventory(int scanned, int measured, int failed, UUID nextCursor) {
    }

    /** 读取素材尺寸与同源访问地址。 */
    public AssetView get(String owner, UUID id) {
        return owned(owner, id).view();
    }

    /** 读取指定用户持有的图片字节。 */
    public byte[] read(String owner, UUID id) {
        return storage.read(owned(owner, id).key());
    }

    /** 在内存中解码供应商返回的单张图片，沿用上传大小和像素限制。无效图片返回 422，不保存原始候选。 */
    public BufferedImage decodeCandidate(byte[] bytes) {
        try {
            return AssetImageCodec.decode(bytes).image();
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CANDIDATE", "候选图无效或超过尺寸限制");
        }
    }

    /** 按与浏览器一致的图片方向读取素材像素，用于图层坐标计算。 */
    public BufferedImage readPixels(String owner, UUID id) {
        try {
            return AssetImageCodec.decodeStored(read(owner, id)).image();
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("无法读取已保存的图片素材", ex);
        }
    }

    private StoredAsset owned(String owner, UUID id) {
        return jdbc.query("""
                SELECT object_key, media_type, width, height FROM asset WHERE owner_id = ? AND id = ?
                """, (row, index) -> new StoredAsset(
                view(id, row.getString("media_type"), row.getInt("width"), row.getInt("height")),
                row.getString("object_key")), owner, id).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ASSET_NOT_FOUND", "素材不存在"));
    }

    private static AssetView view(UUID id, String mediaType, int width, int height) {
        return new AssetView(id, mediaType, width, height, "/api/v1/assets/" + id + "/content");
    }

    static String checksum(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static String originalFilename(String filename) {
        if (filename == null) return null;
        int separator = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        String base = filename.substring(separator + 1).replaceAll("[\\p{Cc}\\p{Cf}]", "").strip();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) return null;
        return base.substring(0, base.offsetByCodePoints(0, Math.min(200, base.codePointCount(0, base.length()))));
    }

    private record StoredAsset(AssetView view, String key) {
    }
}
