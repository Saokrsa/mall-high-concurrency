package com.macro.mall.portal.controller;

import com.macro.mall.common.api.CommonResult;
import com.macro.mall.portal.service.impl.SeckillService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 二开亮点二：高并发秒杀重构接口（对照组 V1 vs 高并发改造版 V2）
 */
@RestController
@Tag(name = "SeckillController", description = "高并发秒杀重构管理")
@RequestMapping("/product/seckill")
public class SeckillController {

    @Autowired
    private SeckillService seckillService;

    @Operation(summary = "1. 预热秒杀库存（重置 MySQL 并加载到 Redis）")
    @RequestMapping(value = "/init", method = {RequestMethod.GET, RequestMethod.POST})
    public CommonResult<Map<String, Object>> init(@RequestParam(defaultValue = "98") Long skuId,
                                                  @RequestParam(defaultValue = "50") Integer stock) {
        return CommonResult.success(seckillService.initSeckillStock(skuId, stock));
    }

    @Operation(summary = "2. 对照组 V1：传统同步直连 MySQL 下单")
    @RequestMapping(value = "/v1", method = {RequestMethod.GET, RequestMethod.POST})
    public CommonResult<String> seckillV1(@RequestParam Long userId,
                                          @RequestParam(defaultValue = "98") Long skuId) {
        return CommonResult.success(seckillService.seckillV1OldDb(userId, skuId));
    }

    @Operation(summary = "3. 改造版 V2：Redisson锁 + Redis Lua预减 + RabbitMQ异步下单")
    @RequestMapping(value = "/v2", method = {RequestMethod.GET, RequestMethod.POST})
    public CommonResult<Map<String, Object>> seckillV2(@RequestParam Long userId,
                                                       @RequestParam(defaultValue = "98") Long skuId) {
        return CommonResult.success(seckillService.seckillV2HighConcurrency(userId, skuId));
    }

    @Operation(summary = "4. 秒杀实时对账（对比 Redis 与 MySQL 库存一致性）")
    @GetMapping("/status")
    public CommonResult<Map<String, Object>> status(@RequestParam(defaultValue = "98") Long skuId) {
        return CommonResult.success(seckillService.getSeckillStatus(skuId));
    }
}
