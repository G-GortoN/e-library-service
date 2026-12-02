# 数据访问与代码阅读指南

[English](data-access.md) | [项目说明](../README.zh-CN.md)

## 分层与职责

后端采用 Java 21、Spring Boot 4.1 与原生 MyBatis。SQL 使用 XML 编写，数据库结构由 Flyway 管理；生产代码不再混用 JPA、JdbcTemplate 或通用 SQL 执行器。

| 目录 | 职责 | 代表文件 |
| --- | --- | --- |
| `controller` | HTTP 参数校验、会话身份、状态码及响应 | `LibraryController` |
| `service` | 业务规则、事务编排、权限归属和通知创建 | `LendingService`、`CatalogService`、`IdentityService`、`AdminQueryService` |
| `mapper` | 具名数据访问方法及参数声明 | `LendingMapper`、`ReservationMapper` |
| `resources/mapper` | SQL、动态条件和显式结果映射 | `LendingMapper.xml`、`CatalogMapper.xml` |
| `entity` | 图书表的类型化快照，不负责数据库建表 | `Book` |
| `repository` | 业务写入的数据库并发边界 | `WriterLock` |
| `support` | 分页、结果取值和单实例限流 | `QueryResults`、`RateLimits` |
| `exception` | 稳定业务错误码与统一 ProblemDetail | `ApiException`、`ApiErrors` |
| `job`、`bootstrap` | 定时维护入口、幂等初始化 | `LibraryJobs`、`SeedData` |

类和方法的中文 JavaDoc 说明职责、输入的含义与调用前提；关键行注释重点解释锁、令牌、预约队列和邮件重试的设计原因。

## 先顺着借阅流程阅读

1. [`LibraryController.borrow()`](../backend/src/main/java/dev/elibrary/controller/LibraryController.java) 从会话读取读者编号，不接受客户端传入他人身份。
2. [`LendingService.borrow()`](../backend/src/main/java/dev/elibrary/service/LendingService.java) 进入 `@Transactional`，先获取 `WriterLock`，再校验账号、图书、借阅额度与预约优先权。
3. [`LendingMapper`](../backend/src/main/java/dev/elibrary/mapper/LendingMapper.java) 表达 `countActiveByReader()`、`insertLoan()` 等明确操作，SQL 及字段映射在[同名 XML](../backend/src/main/resources/mapper/LendingMapper.xml)。
4. [`ReservationQueue`](../backend/src/main/java/dev/elibrary/service/ReservationQueue.java) 处理过期领取窗口并推进队首；领取成功后把相应预约标记为 `CLAIMED`。
5. [`NotificationService`](../backend/src/main/java/dev/elibrary/service/NotificationService.java) 保存去重站内通知，并在启用邮件时保存待发任务。借阅、预约、通知和待发邮件随同一个事务一起提交或回滚。
6. 事务提交之后，独立的定时任务调用 `deliverPending()` 投递已提交的邮件；借阅接口本身不等待 SMTP。

## 为什么选原生 MyBatis

项目包含部分唯一索引、事务级咨询锁、`RETURNING`、`ON CONFLICT`、队列位置与罚款计算、`SKIP LOCKED`。原生 MyBatis 可以直接呈现这些 SQL，同时用 Mapper 接口描述业务数据访问。

MyBatis Plus 的通用 CRUD 能减少基础表操作的代码，但上述核心查询仍然需要自定义 SQL。当前先采用原生 MyBatis，避免引入额外的 CRUD 基类、包装器和分页插件。分页使用校验后的 `LIMIT` / `OFFSET`，列表与总数复用过滤条件。

## Spring 事务、数据库锁、约束分别负责什么

- **Spring `@Transactional`**：通过 MyBatis-Spring 让同一事务中的各个 Mapper 使用 Spring 管理的连接，保证数据库变更一起提交或回滚。
- **`WriterLock`**：事务开始后调用 `ConcurrencyMapper` 中的 `pg_advisory_xact_lock(73190421)`，保护“先检查、再变更”的跨记录规则。只有主动申请同一编号的事务互斥；它不会锁住所有普通查询。离开事务后自动释放，未开启事务时调用会被拒绝。
- **数据库约束**：`uq_loan_active_book` 确保一本书最多只有一条未归还借阅，预约相关部分唯一索引约束有效预约。即使有其他程序绕过业务锁，数据库仍能保护这些可声明的不变量。

固定编号的写锁适合目前单 NAS 的低并发场景。未来若提高写入吞吐，应设计覆盖读者额度和图书占用的细粒度锁及一致加锁顺序，不能简单只锁图书。

## 结果映射与参数绑定

- 所有输入用 `#{parameter}` 绑定。动态条件使用 `<if>` / `<choose>`，没有把调用者输入当作 SQL 语法的 `${sql}` 通道。
- XML 的 `resultMap` 明确声明列名、驼峰属性名和 Java 类型。时间映射为 `Instant`，API 继续输出 ISO 8601 时间；金额使用整数最小货币单位。
- `call-setters-on-nulls=true` 保留 `coverUrl`、`returnedAt` 等空字段，避免迁移后 JSON 契约变化。
- 部分联表响应暂时保留 `Map<String,Object>` 投影，以维持现有前端契约；`autoMapping=false` 和显式字段白名单防止密码摘要、内部费率等意外进入响应。表快照 `Book` 使用 record。
- `INSERT ... RETURNING id` 使用带 `affectData=true`、`flushCache=true` 的 `<select>`，正确标识它既写数据又返回主键。
- 禁用二级缓存，并将一级缓存范围设为 `STATEMENT`，避免缓存影响锁查询、跨 Mapper 写入后的重读或预约推进。
- 已移除 Hibernate 建表校验配置。启动仍运行 Flyway 迁移及其版本校验；Mapper 查询与迁移结构的兼容性由 PostgreSQL 集成测试验证。

## 邮件任务的边界

待发邮件是数据库中的持久化任务。`claimPendingEmails()` 在事务内用 `FOR UPDATE SKIP LOCKED` 领取批次，其他工作线程跳过已锁定任务。当前发送 SMTP 时仍持有该批次事务，慢 SMTP 会延长持锁时间，这是轻量实现的取舍。

稳定事件键保证同一业务通知不会重复入库；SMTP 成功与数据库提交之间仍存在崩溃窗口，因此不承诺邮件恰好投递一次。失败会退避重试，成功后清理邮件正文。

## 验证方式

运行 `cd backend && ./mvnw clean verify`。默认使用 Testcontainers PostgreSQL，也可按[后端说明](../backend/README.zh-CN.md)配置**独立测试库**。测试会清空夹具，不能指向实际使用中的数据库。

回归覆盖借还与续借、同书并发争抢、预约顺序与过期推进、账号及权限、令牌一次性与到期、罚款、CSV 和封面上传、邮件失败重试。MyBatis 迁移另覆盖多 Mapper 事务回滚、空值和时间响应契约、参数绑定和字面通配符搜索、并行邮件任务认领。

`src/test` 内的 `TestDatabase` 只用 JDBC 准备测试数据和独立核对数据库状态，不属于应用的生产数据访问路径。

框架细节可查阅 [MyBatis XML 文档](https://mybatis.org/mybatis-3/sqlmap-xml.html)和 [Spring Boot 4.1 Starter 发布说明](https://github.com/mybatis/spring-boot-starter/releases/tag/mybatis-spring-boot-4.1.0)。
