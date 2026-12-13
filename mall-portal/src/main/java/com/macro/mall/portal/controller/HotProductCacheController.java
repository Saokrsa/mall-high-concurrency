package com.macro.mall.portal.controller;

import com.macro.mall.common.api.CommonResult;
import com.macro.mall.portal.domain.HotProductEntity;
import com.macro.mall.portal.service.impl.HotProductCacheService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 二开亮点一：热点商品多级缓存与 MyBatis-Plus 演示接口
 */
@RestController
@Tag(name = "HotProductCacheController", description = "热点商品多级缓存管理")
@RequestMapping("/product/hot")
public class HotProductCacheController {

    @Autowired
    private HotProductCacheService hotProductCacheService;

    @Operation(summary = "多级缓存查询热点商品详情（L1 Caffeine -> L2 Redis -> MySQL）")
    @GetMapping("/{id}")
    public CommonResult<Map<String, Object>> getHotProduct(@PathVariable Long id) {
        return CommonResult.success(hotProductCacheService.getHotProduct(id));
    }

    @Operation(summary = "MyBatis-Plus LambdaQueryWrapper 查询销量 Top5 商品")
    @GetMapping("/top")
    public CommonResult<List<HotProductEntity>> listTop5() {
        return CommonResult.success(hotProductCacheService.listTop5HotProducts());
    }

    @Operation(summary = "主动淘汰指定商品的 L1+L2 缓存")
    @PostMapping("/evict/{id}")
    public CommonResult<String> evict(@PathVariable Long id) {
        hotProductCacheService.evictCache(id);
        return CommonResult.success("已淘汰商品 " + id + " 的本地与 Redis 缓存");
    }
}
