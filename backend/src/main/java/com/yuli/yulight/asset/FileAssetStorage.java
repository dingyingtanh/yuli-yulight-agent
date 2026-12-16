package com.yuli.yulight.asset;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

@Component
@Conditional(AssetStorageConditions.Local.class)
final class FileAssetStorage implements AssetStorage {

    private final Path root;

    FileAssetStorage(@Value("${yulight.storage.local-root:./data/assets}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        try {
            Files.createDirectories(root);
            Files.write(path(key), content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            throw new UncheckedIOException("保存素材失败", ex);
        }
    }

    @Override
    public byte[] read(String key) {
        try {
            return Files.readAllBytes(path(key));
        } catch (IOException ex) {
            throw new UncheckedIOException("读取素材失败", ex);
        }
    }

    @Override
    public long size(String key) {
        try {
            var attributes = Files.readAttributes(path(key), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) {
                throw new IllegalStateException("素材对象不是普通文件");
            }
            return attributes.size();
        } catch (IOException ex) {
            throw new UncheckedIOException("读取素材大小失败", ex);
        }
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(path(key));
        } catch (IOException ex) {
            throw new UncheckedIOException("删除暂存素材失败", ex);
        }
    }

    private Path path(String key) {
        Path path = root.resolve(key).normalize();
        if (!root.equals(path.getParent())) {
            throw new IllegalStateException("素材对象键非法");
        }
        return path;
    }
}
