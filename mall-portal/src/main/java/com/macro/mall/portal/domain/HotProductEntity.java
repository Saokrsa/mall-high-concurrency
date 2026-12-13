package com.macro.mall.portal.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 热点商品实体（使用 MyBatis-Plus 映射 pms_product 表）
 */
@Data
@TableName("pms_product")
public class HotProductEntity implements Serializable {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String pic;
    private BigDecimal price;
    private Integer sale;
    private Integer stock;
    private Integer publishStatus;
    private Integer deleteStatus;
}
