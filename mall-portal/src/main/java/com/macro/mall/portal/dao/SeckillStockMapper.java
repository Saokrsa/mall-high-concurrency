package com.macro.mall.portal.dao;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Map;

/**
 * 秒杀库存原子操作 Mapper（修复原项目 lockStock 先查后改的并发超卖缺陷）
 */
public interface SeckillStockMapper {

    /**
     * 原子乐观锁扣减库存：利用 InnoDB 行锁 + 条件判断 stock - lock_stock >= qty，彻底杜绝超卖
     * @return 影响行数（1=扣减成功，0=库存不足）
     */
    @Update("UPDATE pms_sku_stock SET lock_stock = lock_stock + #{qty} WHERE id = #{skuId} AND stock - lock_stock >= #{qty}")
    int atomicLockStock(@Param("skuId") Long skuId, @Param("qty") Integer qty);

    /**
     * 重置指定 SKU 库存用于秒杀活动预热与压测
     */
    @Update("UPDATE pms_sku_stock SET stock = #{stock}, lock_stock = 0 WHERE id = #{skuId}")
    int resetStock(@Param("skuId") Long skuId, @Param("stock") Integer stock);

    /**
     * 查询当前 SKU 在 MySQL 中的真实库存与锁定库存
     */
    @Select("SELECT id, product_id AS productId, stock, lock_stock AS lockStock FROM pms_sku_stock WHERE id = #{skuId}")
    Map<String, Object> getStockInfo(@Param("skuId") Long skuId);
}
