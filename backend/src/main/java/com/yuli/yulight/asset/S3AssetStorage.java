package com.yuli.yulight.asset;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@Component
@Conditional(AssetStorageConditions.ObjectStorage.class)
@EnableConfigurationProperties(S3AssetStorage.CosClientProperties.class)
final class S3AssetStorage implements AssetStorage {

    private final String bucket;
    private final String folderPrefix;
    private final S3Client client;

    S3AssetStorage(@Value("${yulight.storage.endpoint:}") String endpoint,
                   @Value("${yulight.storage.bucket:yulight-assets}") String bucket,
                   @Value("${yulight.storage.region:us-east-1}") String region,
                   @Value("${yulight.storage.path-style:true}") boolean pathStyle,
                   @Value("${yulight.storage.request-checksum-calculation:}") String requestChecksumCalculation,
                   @Value("${yulight.storage.access-key:}") String accessKey,
                   @Value("${yulight.storage.secret-key:}") String secretKey,
                   CosClientProperties cosClient) {
        if (StringUtils.hasText(cosClient.host())) {
            if (!StringUtils.hasText(cosClient.region()) || !StringUtils.hasText(cosClient.bucket())) {
                throw new IllegalArgumentException("启用腾讯云 COS 时必须配置 cos.client.region 和 cos.client.bucket");
            }
            this.bucket = cosClient.bucket();
            this.folderPrefix = folderPrefix(cosClient.folder());
            this.client = createClient(cosClient.host(), cosClient.region(), false,
                    RequestChecksumCalculation.WHEN_REQUIRED, cosClient.secretId(), cosClient.secretKey());
            return;
        }

        this.bucket = bucket;
        this.folderPrefix = "";
        var checksum = requestChecksumCalculation.isBlank()
                ? null : RequestChecksumCalculation.valueOf(requestChecksumCalculation);
        this.client = createClient(endpoint, region, pathStyle, checksum, accessKey, secretKey);
    }

    private static String folderPrefix(String folder) {
        if (!StringUtils.hasText(folder)) {
            return "";
        }
        String path = folder.strip();
        if (path.startsWith("/") || path.contains("//") || path.contains("\\")
                || path.codePoints().anyMatch(Character::isISOControl)
                || Arrays.stream(path.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals(".."))) {
            throw new IllegalArgumentException("cos.client.folder 必须是有效的相对文件夹路径");
        }
        return path.endsWith("/") ? path : path + "/";
    }

    private static S3Client createClient(String endpoint, String region, boolean pathStyle,
                                         RequestChecksumCalculation checksum, String accessKey, String secretKey) {
        var builder = S3Client.builder()
                .region(Region.of(region))
                .overrideConfiguration(config -> config.apiCallAttemptTimeout(Duration.ofSeconds(10))
                        .apiCallTimeout(Duration.ofSeconds(30)));
        if (!endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(pathStyle);
        }
        if (checksum != null) {
            builder.requestChecksumCalculation(checksum);
        }
        if (StringUtils.hasText(accessKey) || StringUtils.hasText(secretKey)) {
            builder.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)));
        }
        return builder.build();
    }

    @Override
    public String keyForNewAsset(String fileName) {
        return folderPrefix + fileName;
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        client.putObject(request -> request.bucket(bucket).key(key).contentType(contentType), RequestBody.fromBytes(content));
    }

    @Override
    public byte[] read(String key) {
        return client.getObjectAsBytes(request -> request.bucket(bucket).key(key)).asByteArray();
    }

    @Override
    public long size(String key) {
        // 管理端按小批盘点，限制每个元数据请求的最长等待时间。
        var response = client.headObject(request -> request.bucket(bucket).key(key)
                .overrideConfiguration(settings -> settings.apiCallAttemptTimeout(Duration.ofSeconds(2))
                        .apiCallTimeout(Duration.ofSeconds(3))));
        Long bytes = response.contentLength();
        if (bytes == null) {
            throw new IllegalStateException("素材存储未返回对象大小");
        }
        return bytes;
    }

    @Override
    public void delete(String key) {
        client.deleteObject(request -> request.bucket(bucket).key(key));
    }

    @PreDestroy
    void close() {
        client.close();
    }

    @ConfigurationProperties("cos.client")
    record CosClientProperties(String host, String secretId, String secretKey, String region, String bucket,
                               String folder) {
    }
}
