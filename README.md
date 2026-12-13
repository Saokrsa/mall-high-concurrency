# 高并发微服务电商平台（Spring Cloud + Redis 多级缓存 + 秒杀重构）

本项目基于经典开源电商微服务架构 `mall-swarm` 进行深度源码改造与高并发二次开发，覆盖 **JDK 17 + Spring Boot 3.5 + Spring Cloud 2025 + Spring Cloud Alibaba 2025** 全链路技术栈，重点重构了**热点商品多级缓存**与**高并发秒杀下单链路**，并完成了 1000 并发压测与数据一致性对账验证。

---

## 一、 核心技术栈

| 分类 | 技术组件 | 项目落地场景 |
| :--- | :--- | :--- |
| **核心框架** | Java 17、Spring Boot 3.5、SpringMVC、Maven 多模块 | 聚合微服务工程管理、RESTful API 与统一异常处理 |
| **微服务治理** | Nacos、Spring Cloud Gateway、OpenFeign、Sentinel | 服务注册发现、动态配置热更新（`@RefreshScope`）、网关路由与 Sa-Token 统一鉴权、跨服务声明式调用、接口限流熔断 |
| **数据与缓存** | MySQL 8、MyBatis、MyBatis-Plus 3.5、Caffeine、Redis 7、Redisson | 订单事务与双字段锁库存、MP 零 SQL 条件查询、L1+L2 多级缓存、分布式锁与 Lua 原子脚本 |
| **消息队列** | RabbitMQ 3.13 | TTL + 死信队列（DLX）实现订单超时自动取消；秒杀异步削峰落库与消费端幂等防重 |
| **运维与部署** | Linux、Docker、Docker Compose、Nginx、Git | Nginx 反向代理与多实例负载均衡、Docker Compose 一键编排六大中间件 |

---

## 二、 系统整体架构

```text
                       用户浏览器 / 客户端
                                │
                                ▼  (80 端口：反向代理、动静分离、负载均衡)
                           [Nginx :80]
                                │
                                ▼  (8201 端口：路由转发 StripPrefix + Sa-Token 统一鉴权)
              [Spring Cloud Gateway (mall-gateway :8201)]
                     │                              │
        (注册发现 / 动态配置)                    (Token / 权限校验)
                     ▼                              ▼
               [Nacos :8848]                  [Redis 7 :6379]
                     │
           ┌─────────┴──────────┐
           │ /mall-auth/**      │ /mall-portal/**
           ▼                    ▼
  [mall-auth :8401] ──OpenFeign──► [mall-portal :8085] ◄── [Sentinel :8858 限流熔断]
                                        │
                      ┌─────────────────┼─────────────────┐
                      ▼                 ▼                 ▼
            [L1 Caffeine 内存]     [MySQL 8 :3306]   [RabbitMQ :5672]
            (热品缓存 / 售罄标记)   (MyBatis-Plus/事务) (延迟关单 / 秒杀削峰)
```

---

## 三、 核心二次开发亮点

### 亮点 1：MyBatis-Plus 集成 + Caffeine/Redis 多级缓存（防穿透、击穿、雪崩）
- **核心代码**：`HotProductCacheService.java`、`LocalCacheConfig.java`、`HotProductCacheController.java`
- **架构设计**：
  - 排除旧 `mybatis-spring-boot-starter` 冲突，无缝整合 **MyBatis-Plus 3.5.12** 与原有 MBG XML Mapper，使用 `BaseMapper` + `LambdaQueryWrapper` 实现零 XML 热点查询；
  - 搭建 **L1 Caffeine（JVM 本地微秒级缓存）→ L2 Redis（分布式共享缓存）→ MySQL** 三级查询链路，热点商品详情二次访问降至 **0ms**；
  - 落地缓存三兄弟防护：**空值占位 `"NULL_OBJ"`（60s 短 TTL）防缓存穿透**、**Redis `SETNX` 互斥锁 + Double-Check 防缓存击穿**、**`1800s + 0~300s` 随机抖动 TTL 防缓存雪崩**。

### 亮点 2：高并发秒杀下单链路重构（0 超卖、DB 写压力降 95%）
- **核心代码**：`SeckillService.java`、`SeckillOrderReceiver.java`、`SeckillStockMapper.java`、`RedissonConfig.java`
- **痛点修复**：针对原项目 `lockStock` “先查后改” 存在的并发超卖缺陷，重构为四层防护链路：
  1. **JVM 内存售罄标记（`ConcurrentHashMap`）**：售罄后直接 0ms 快速失败，卸载 90%+ 无效 Redis/MQ 网络流量；
  2. **Redisson 分布式锁**：按 `userId + skuId` 加非阻塞锁（触发 WatchDog 看门狗自动续期 + `isHeldByCurrentThread()` 防误删），拦截同用户脚本连点；
  3. **Redis + Lua 原子脚本**：在 Redis 单线程内一次性原子完成 `库存校验 + 已购 Set 判重（一人一单）+ DECR 扣减 + SADD 登记`，彻底杜绝超卖；
  4. **RabbitMQ 异步削峰 + 消费端幂等 + MySQL 乐观锁**：使用雪花算法生成唯一 `orderSn`，JSON 序列化发往 MQ 异步落库；消费端通过 `setIfAbsent` 实现幂等防重，配合 `UPDATE pms_sku_stock SET lock_stock = lock_stock + #{qty} WHERE id = #{skuId} AND stock - lock_stock >= #{qty}` 原子兜底。

#### 1000 并发压测实测对比（库存 50 件，SKU=98）

| 压测指标 | V1 传统直连 MySQL | V2 秒杀重构版（JVM 标记 + Redisson + Lua + MQ） | 优化效果 |
| :--- | :---: | :---: | :--- |
| **1000 请求总耗时** | `672 ms` | **`380 ms`** | **耗时降低 43.5%** |
| **实测 QPS** | `1488.1` | **`2631.6`** | **吞吐量提升 76.8%** |
| **MySQL 实际写请求数** | 1000 次 | **仅 50 次（异步匀速落库）** | **DB 写压力骤降 95%** |
| **数据一致性对账** | — | `Redis 剩余 0` / `已购 50 人` / `MySQL lock_stock = 50` | **0 超卖、0 少卖、100% 一致** |

---

## 四、 快速启动指南

1. **一键拉起中间件**：
   ```bash
   docker compose -f docker-compose-middleware.yml up -d
   ```
2. **启动核心微服务**（JDK 17 + Maven 3.9）：
   - 依次启动 `MallGatewayApplication`（8201）、`MallAuthApplication`（8401）、`MallPortalApplication`（8085）
3. **核心接口验收**：
   - 多级缓存查询：`GET http://localhost:8201/mall-portal/product/hot/26`
   - MyBatis-Plus 销量 Top5：`GET http://localhost:8201/mall-portal/product/hot/top`
   - 秒杀预热：`GET http://localhost:8201/mall-portal/product/seckill/init?skuId=98&stock=50`
   - 秒杀下单 V2：`GET http://localhost:8201/mall-portal/product/seckill/v2?userId=1001&skuId=98`
   - 秒杀对账：`GET http://localhost:8201/mall-portal/product/seckill/status?skuId=98`

---

> 致谢：基础电商业务脚手架源自开源项目 `macrozheng/mall-swarm`，在此基础上完成了 Spring Cloud 限流/热配置集成、MyBatis-Plus 多级缓存与高并发秒杀全链路重构。
