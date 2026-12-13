package com.macro.mall.portal.config;

import org.springframework.amqp.core.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 秒杀异步下单 RabbitMQ 交换机与队列配置
 */
@Configuration
public class SeckillMqConfig {

    public static final String SECKILL_EXCHANGE = "mall.seckill.direct";
    public static final String SECKILL_QUEUE = "mall.seckill.order";
    public static final String SECKILL_ROUTING_KEY = "mall.seckill.order";

    @Bean
    public DirectExchange seckillDirectExchange() {
        return ExchangeBuilder.directExchange(SECKILL_EXCHANGE).durable(true).build();
    }

    @Bean
    public Queue seckillOrderQueue() {
        return QueueBuilder.durable(SECKILL_QUEUE).build();
    }

    @Bean
    public Binding seckillOrderBinding(DirectExchange seckillDirectExchange, Queue seckillOrderQueue) {
        return BindingBuilder.bind(seckillOrderQueue).to(seckillDirectExchange).with(SECKILL_ROUTING_KEY);
    }
}
