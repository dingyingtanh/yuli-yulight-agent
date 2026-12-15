package com.yuli.yulight.asset;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

final class AssetStorageConditions {

    private AssetStorageConditions() {
    }

    // 配置了 COS 地址时优先启用 COS，其余情况沿用存储类型设置。
    private static String storageType(Environment environment) {
        if (StringUtils.hasText(environment.getProperty("cos.client.host"))) {
            return "s3";
        }
        return environment.getProperty("yulight.storage.type", "local");
    }

    static final class Local implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return "local".equalsIgnoreCase(storageType(context.getEnvironment()));
        }
    }

    static final class ObjectStorage implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return "s3".equalsIgnoreCase(storageType(context.getEnvironment()));
        }
    }
}
