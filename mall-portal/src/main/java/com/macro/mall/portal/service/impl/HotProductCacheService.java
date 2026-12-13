package com.macro.mall.portal.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.macro.mall.portal.dao.HotProductMapper;
import com.macro.mall.portal.domain.HotProductEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 热点商品多级缓存服务（L1 Caffeine + L2 Redis + MyBatis-Plus MySQL）
 * 解决：缓存穿透（空值占位）、缓存击穿（互斥锁）、缓存雪崩（随机TTL）
 */
@Service
public class HotProductCacheService {

    private static final String REDIS_KEY_PREFIX = "mall:hot:product:";
    private static final String LOCK_KEY_PREFIX = "mall:lock:hot:product:";
    private static final String NULL_PLACEHOLDER = "NULL_OBJ";

    @Autowired
    private HotProductMapper hotProductMapper;

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    @Autowired
    @Qualifier("hotProductLocalCache")
    private Cache<Long, Object> localCache;

    /**
     * 多级缓存查询热点商品（返回商品 + 命中层级 + 耗时）
     */
    public Map<String, Object> getHotProduct(Long id) {
        long start = System.currentTimeMillis();
        Map<String, Object> result = new HashMap<>();

        // 1. 先查 L1 本地缓存（Caffeine，微秒级）
        Object localVal = localCache.getIfPresent(id);
        if (localVal != null) {
            result.put("cacheSource", NULL_PLACEHOLDER.equals(localVal) ? "L1_CAFFEINE_NULL_GUARD" : "L1_CAFFEINE");
            result.put("product", NULL_PLACEHOLDER.equals(localVal) ? null : localVal);
            result.put("costMs", System.currentTimeMillis() - start);
            return result;
        }

        // 2. 再查 L2 分布式缓存（Redis，毫秒级）
        String redisKey = REDIS_KEY_PREFIX + id;
        Object redisVal = redisTemplate.opsForValue().get(redisKey);
        if (redisVal != null) {
            // 回填 L1 本地缓存
            localCache.put(id, redisVal);
            result.put("cacheSource", NULL_PLACEHOLDER.equals(redisVal) ? "L2_REDIS_NULL_GUARD" : "L2_REDIS");
            result.put("product", NULL_PLACEHOLDER.equals(redisVal) ? null : redisVal);
            result.put("costMs", System.currentTimeMillis() - start);
            return result;
        }

        // 3. L1 和 L2 均未命中 -> 使用 Redis SETNX 互斥锁防“缓存击穿”（只放 1 个线程去查 MySQL）
        String lockKey = LOCK_KEY_PREFIX + id;
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(lockKey, "1", 10, TimeUnit.SECONDS);
        if (Boolean.TRUE.equals(locked)) {
            try {
                // 双重检查（Double-Check）：拿到锁后再查一次 Redis，防止上一个线程刚重建完
                Object doubleCheck = redisTemplate.opsForValue().get(redisKey);
                if (doubleCheck != null) {
                    localCache.put(id, doubleCheck);
                    result.put("cacheSource", "L2_REDIS_DOUBLE_CHECK");
                    result.put("product", NULL_PLACEHOLDER.equals(doubleCheck) ? null : doubleCheck);
                    result.put("costMs", System.currentTimeMillis() - start);
                    return result;
                }

                // 4. 真正使用 MyBatis-Plus 查询 MySQL
                HotProductEntity entity = hotProductMapper.selectById(id);
                if (entity == null || Integer.valueOf(1).equals(entity.getDeleteStatus())) {
                    // 防缓存穿透：数据库不存在该商品，写入短 TTL 空值占位（60秒）
                    redisTemplate.opsForValue().set(redisKey, NULL_PLACEHOLDER, 60, TimeUnit.SECONDS);
                    localCache.put(id, NULL_PLACEHOLDER);
                    result.put("cacheSource", "MYSQL_DB_NOT_FOUND_CACHED_NULL");
                    result.put("product", null);
                } else {
                    // 防缓存雪崩：基础 TTL 30 分钟 + 0~300 秒随机抖动，打散过期时间
                    long randomTtl = 1800 + ThreadLocalRandom.current().nextLong(300);
                    redisTemplate.opsForValue().set(redisKey, entity, randomTtl, TimeUnit.SECONDS);
                    localCache.put(id, entity);
                    result.put("cacheSource", "MYSQL_DB");
                    result.put("product", entity);
                }
                result.put("costMs", System.currentTimeMillis() - start);
                return result;
            } finally {
                // 释放互斥锁
                redisTemplate.delete(lockKey);
            }
        } else {
            // 未抢到锁的并发线程短暂休眠后重试，走缓存读取，避免并发打垮 MySQL
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return getHotProduct(id);
        }
    }

    /**
     * 使用 MyBatis-Plus LambdaQueryWrapper 查询销量 Top 5 上架商品
     */
    public List<HotProductEntity> listTop5HotProducts() {
        LambdaQueryWrapper<HotProductEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(HotProductEntity::getDeleteStatus, 0)
               .eq(HotProductEntity::getPublishStatus, 1)
               .orderByDesc(HotProductEntity::getSale)
               .last("LIMIT 5");
        return hotProductMapper.selectList(wrapper);
    }

    /**
     * 模拟商品修改后主动失效 L1 + L2 缓存（保证缓存一致性）
     */
    public void evictCache(Long id) {
        redisTemplate.delete(REDIS_KEY_PREFIX + id);
        localCache.invalidate(id);
    }
}
