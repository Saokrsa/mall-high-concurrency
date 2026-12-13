package com.macro.mall.portal.domain;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 秒杀异步下单 MQ 消息体
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SeckillMessage implements Serializable {
    private String orderSn;
    private Long userId;
    private Long skuId;
    private Integer quantity;
}
