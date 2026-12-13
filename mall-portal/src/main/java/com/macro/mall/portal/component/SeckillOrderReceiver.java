package com.macro.mall.portal.component;

import cn.hutool.json.JSONUtil;
import com.macro.mall.portal.config.SeckillMqConfig;
import com.macro.mall.portal.dao.SeckillStockMapper;
import com.macro.mall.portal.domain.SeckillMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 秒杀异步下单 RabbitMQ 消费者（削峰落库 + 消费端幂等防重）
 */
@Component
public class SeckillOrderReceiver {

    private static final Logger LOGGER = LoggerFactory.getLogger(SeckillOrderReceiver.class);
    private static final String CONSUMED_KEY_PREFIX = "mall:seckill:consumed:";

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private SeckillStockMapper seckillStockMapper;

    @RabbitListener(queues = SeckillMqConfig.SECKILL_QUEUE)
    public void handleSeckillOrder(String messageJson) {
        SeckillMessage message = JSONUtil.toBean(messageJson, SeckillMessage.class);
        String orderSn = message.getOrderSn();
        // 1. 消费端幂等性校验：防止 RabbitMQ 网络重试导致同一条订单重复扣库
        Boolean firstConsume = stringRedisTemplate.opsForValue()
                .setIfAbsent(CONSUMED_KEY_PREFIX + orderSn, "1", 24, TimeUnit.HOURS);
        if (!Boolean.TRUE.equals(firstConsume)) {
            LOGGER.warn("【秒杀幂等拦截】重复消息已忽略，orderSn={}", orderSn);
            return;
        }

        // 2. 执行 MySQL 乐观锁原子扣减库存
        int updated = seckillStockMapper.atomicLockStock(message.getSkuId(), message.getQuantity());
        if (updated > 0) {
            LOGGER.info("【秒杀异步落库成功】orderSn={}, userId={}, skuId={}",
                    orderSn, message.getUserId(), message.getSkuId());
        } else {
            LOGGER.error("【秒杀落库库存不足】orderSn={}, skuId={}", orderSn, message.getSkuId());
        }
    }
}
