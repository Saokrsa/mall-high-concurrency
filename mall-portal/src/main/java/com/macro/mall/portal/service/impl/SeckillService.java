package com.macro.mall.portal.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.json.JSONUtil;
import com.macro.mall.portal.config.SeckillMqConfig;
import com.macro.mall.portal.dao.SeckillStockMapper;
import com.macro.mall.portal.domain.SeckillMessage;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 二开亮点二：高并发秒杀核心服务
 * 核心链路：Redisson分布式锁(防同用户并发) -> Redis+Lua原子预减库存(防超卖+一人一单) -> RabbitMQ异步削峰落库
 */
@Service
public class SeckillService {

    private static final Logger LOGGER = LoggerFactory.getLogger(SeckillService.class);

    private static final String STOCK_KEY_PREFIX = "mall:seckill:stock:";
    private static final String BOUGHT_SET_PREFIX = "mall:seckill:bought:";
    private static final String USER_LOCK_PREFIX = "mall:seckill:lock:user:";

    /**
     * JVM 内存售罄标记：一旦 Redis 返回售罄，后续请求 0ms 直接拦截，不再消耗任何 Redis/Redisson/MQ 网络 IO
     */
    private final ConcurrentHashMap<Long, Boolean> localSoldOutMap = new ConcurrentHashMap<>();

    /**
     * Lua 脚本：在 Redis 单线程内原子完成三件事，绝不超卖、绝不一人多单！
     * KEYS[1] = 库存 Key (mall:seckill:stock:{skuId})
     * KEYS[2] = 已购用户 Set Key (mall:seckill:bought:{skuId})
     * ARGV[1] = 当前用户 userId
     * 返回值：1 = 抢购成功；0 = 库存不足；-1 = 重复下单；-2 = 秒杀未预热
     */
    private static final DefaultRedisScript<Long> SECKILL_LUA_SCRIPT;

    static {
        SECKILL_LUA_SCRIPT = new DefaultRedisScript<>();
        SECKILL_LUA_SCRIPT.setResultType(Long.class);
        SECKILL_LUA_SCRIPT.setScriptText(
                "local stockStr = redis.call('get', KEYS[1]); " +
                "if (not stockStr) then return -2; end; " +
                "if (redis.call('sismember', KEYS[2], ARGV[1]) == 1) then return -1; end; " +
                "local stock = tonumber(stockStr); " +
                "if (stock <= 0) then return 0; end; " +
                "redis.call('decr', KEYS[1]); " +
                "redis.call('sadd', KEYS[2], ARGV[1]); " +
                "return 1;"
        );
    }

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private RedissonClient redissonClient;

    @Autowired
    private AmqpTemplate amqpTemplate;

    @Autowired
    private SeckillStockMapper seckillStockMapper;

    /**
     * 1. 秒杀活动预热：同步重置 MySQL 库存并加载到 Redis
     */
    public Map<String, Object> initSeckillStock(Long skuId, Integer stock) {
        seckillStockMapper.resetStock(skuId, stock);
        stringRedisTemplate.opsForValue().set(STOCK_KEY_PREFIX + skuId, String.valueOf(stock), 1, TimeUnit.HOURS);
        stringRedisTemplate.delete(BOUGHT_SET_PREFIX + skuId);
        localSoldOutMap.put(skuId, false);
        Map<String, Object> info = new HashMap<>();
        info.put("skuId", skuId);
        info.put("initStock", stock);
        info.put("message", "秒杀库存预热完成（MySQL 与 Redis 已对齐）");
        return info;
    }

    /**
     * 2. 对照组 V1：传统同步直连 MySQL 下单（压测对比用）
     */
    public String seckillV1OldDb(Long userId, Long skuId) {
        int updated = seckillStockMapper.atomicLockStock(skuId, 1);
        if (updated == 0) {
            return "V1_SOLD_OUT";
        }
        return "V1_OK_" + IdUtil.getSnowflakeNextIdStr();
    }

    /**
     * 3. 改造版 V2：Redisson 分布式锁 + Redis Lua 原子预减库存 + RabbitMQ 异步削峰下单
     */
    public Map<String, Object> seckillV2HighConcurrency(Long userId, Long skuId) {
        Map<String, Object> res = new HashMap<>();

        // 0) JVM 内存售罄快速失败：抢光后直接 0ms 返回，彻底卸载 Redis 与 Redisson 压力
        if (Boolean.TRUE.equals(localSoldOutMap.get(skuId))) {
            res.put("status", "SOLD_OUT");
            res.put("msg", "手慢了，商品已抢光！");
            return res;
        }

        String lockKey = USER_LOCK_PREFIX + userId + ":" + skuId;
        RLock lock = redissonClient.getLock(lockKey);

        // 1) Redisson 分布式锁（非阻塞尝试加锁，防止同一个用户瞬间连点多次请求）
        //    不传 leaseTime 时自动触发 WatchDog 看门狗续期机制（默认30秒，每10秒续期）
        boolean locked = false;
        try {
            locked = lock.tryLock(0, TimeUnit.SECONDS);
            if (!locked) {
                res.put("status", "TOO_FAST");
                res.put("msg", "请勿重复点击，正在处理您的抢购请求");
                return res;
            }

            // 2) 执行 Redis + Lua 原子脚本（一次性完成：查重 + 查库存 + 扣库存 + 记已购）
            Long luaResult = stringRedisTemplate.execute(
                    SECKILL_LUA_SCRIPT,
                    Arrays.asList(STOCK_KEY_PREFIX + skuId, BOUGHT_SET_PREFIX + skuId),
                    String.valueOf(userId)
            );

            if (luaResult == null || luaResult == -2L) {
                res.put("status", "NOT_INIT");
                res.put("msg", "秒杀活动尚未预热，请先调用 /init 初始化库存");
                return res;
            }
            if (luaResult == -1L) {
                res.put("status", "REPEAT");
                res.put("msg", "每人限购一件，您已经抢购过该商品");
                return res;
            }
            if (luaResult == 0L) {
                localSoldOutMap.put(skuId, true);
                res.put("status", "SOLD_OUT");
                res.put("msg", "手慢了，商品已抢光！");
                return res;
            }

            // 3) 抢购资格锁定成功！生成雪花算法订单号，转 JSON 发往 RabbitMQ 异步落库（避免 JDK 反序列化安全限制）
            String orderSn = IdUtil.getSnowflakeNextIdStr();
            SeckillMessage msg = new SeckillMessage(orderSn, userId, skuId, 1);
            amqpTemplate.convertAndSend(SeckillMqConfig.SECKILL_EXCHANGE, SeckillMqConfig.SECKILL_ROUTING_KEY, JSONUtil.toJsonStr(msg));

            res.put("status", "QUEUED");
            res.put("orderSn", orderSn);
            res.put("msg", "抢购成功！正在异步生成订单");
            return res;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            res.put("status", "ERROR");
            res.put("msg", "系统繁忙，请重试");
            return res;
        } finally {
            // 仅当当前线程确实持有锁时才释放，防止误删他人锁
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 4. 对账查询：同时查看 Redis 剩余库存、已抢购人数与 MySQL 实际锁定库存
     */
    public Map<String, Object> getSeckillStatus(Long skuId) {
        Map<String, Object> status = new HashMap<>();
        String redisStock = stringRedisTemplate.opsForValue().get(STOCK_KEY_PREFIX + skuId);
        Long boughtCount = stringRedisTemplate.opsForSet().size(BOUGHT_SET_PREFIX + skuId);
        Map<String, Object> dbInfo = seckillStockMapper.getStockInfo(skuId);
        status.put("skuId", skuId);
        status.put("redisRemainStock", redisStock);
        status.put("redisBoughtUserCount", boughtCount);
        status.put("mysqlStockInfo", dbInfo);
        return status;
    }
}
