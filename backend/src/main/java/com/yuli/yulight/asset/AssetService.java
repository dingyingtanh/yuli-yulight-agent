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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 保存上传和处理后的素材，所有读取均校验素材归属。 */
@Service
public class AssetService {

    // 与 asset.object_key 的数据库长度限制一致。
    private static final int MAX_OBJECT_KEY_LENGTH = 128;

    private final JdbcTemplate jdbc;
    private final AssetStorage storage;

    AssetService(JdbcTemplate jdbc, AssetStorage storage) {
        this.jdbc = jdbc;
        this.storage = storage;
    }

    /** 校验实际媒体类型和尺寸，并将图片保存给指定用户。 */
    public AssetView create(String owner, byte[] bytes) {
        AssetImageCodec.DecodedImage decoded;
        try {
            decoded = AssetImageCodec.decode(bytes);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_IMAGE", ex.getMessage());
        }
        BufferedImage image = decoded.image();
        return store(owner, bytes, decoded.contentType(), image.getWidth(), image.getHeight());
    }

    /** 保存由已验证素材生成的 PNG，保留颜色与透明通道。 */
    public AssetView createProcessed(String owner, BufferedImage image) {
        try {
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "PNG", output)) {
                throw new IllegalStateException("PNG 编码器不可用");
            }
            return store(owner, output.toByteArray(), "image/png", image.getWidth(), image.getHeight());
        } catch (IOException ex) {
            throw new UncheckedIOException("写入编辑后图片失败", ex);
        }
    }

    private AssetView store(String owner, byte[] bytes, String mediaType, int width, int height) {
        UUID id = UUID.randomUUID();
        String fileName = id + ("image/png".equals(mediaType) ? ".png" : ".jpg");
        String key = storage.keyForNewAsset(fileName);
        if (key.codePointCount(0, key.length()) > MAX_OBJECT_KEY_LENGTH) {
            throw new IllegalStateException("素材对象键超过 128 个字符，请缩短存储文件夹路径");
        }
        var view = view(id, mediaType, width, height);
        storage.put(key, bytes, view.contentType());
        boolean inTransaction = TransactionSynchronizationManager.isSynchronizationActive();
        if (inTransaction) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        storage.delete(key);
                    }
                }
            });
        }
        try {
            jdbc.update("""
                    INSERT INTO asset(id, owner_id, object_key, media_type, width, height, sha256)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, id, owner, key, view.contentType(), view.width(), view.height(), checksum(bytes));
        } catch (RuntimeException ex) {
            if (!inTransaction) {
                try {
                    storage.delete(key);
                } catch (RuntimeException cleanupFailure) {
                    ex.addSuppressed(cleanupFailure);
                }
            }
            throw ex;
        }
        return view;
    }

    /** 读取素材尺寸与同源访问地址。 */
    public AssetView get(String owner, UUID id) {
        return owned(owner, id).view();
    }

    /** 读取指定用户持有的图片字节。 */
    public byte[] read(String owner, UUID id) {
        return storage.read(owned(owner, id).key());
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

    private record StoredAsset(AssetView view, String key) {
    }
}
