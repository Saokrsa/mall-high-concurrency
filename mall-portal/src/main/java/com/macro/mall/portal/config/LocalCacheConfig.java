package com.macro.mall.portal.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

/**
 * L1 JVM 本地缓存配置（Caffeine）
 */
@Configuration
public class LocalCacheConfig {

    @Bean("hotProductLocalCache")
    public Cache<Long, Object> hotProductLocalCache() {
        return Caffeine.newBuilder()
                // 最多缓存 1000 个热点商品，超出按 W-TinyLFU 算法淘汰，防止 JVM OOM
                .maximumSize(1000)
                // 写入后 3 分钟过期，降低多实例间本地缓存不一致窗口
                .expireAfterWrite(3, TimeUnit.MINUTES)
                .build();
    }
}
