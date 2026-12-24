# 需求与验收追踪

> 本文只追踪实现与验证，不重写业务规则。业务结果以[需求基线 V1](business/07_需求基线_V1.md)、[业务决策记录](business/08_业务决策记录_V1.md)及各 BP/AC 为准；[领域词典](domain.md)和[模块规则](README.md)帮助开发者理解术语与边界。

2026-12-13：M1/M2/M3/D 通过公开接口完成联调。管理端接入教室、座位、开放计划、预约时长与授权写入。下表按场景列出验证证据，待验收表示仍需负责人确认。

| 流程与 AC | 实现 | 验证证据 | 状态 |
|---|---|---|---|
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-01～03、06、24/25/27/35 | [预约查询和写入核心](../src/main/java/org/roomreservation/seatbooking/internal/persistence/JdbcSeatBookings.java)；已接入 D 主数据与 Web/HTTP 入口 | [时段单测](../src/test/java/org/roomreservation/seatbooking/internal/application/SeatBookingWindowTest.java)、[PostgreSQL 预约测试](../src/test/java/org/roomreservation/seatbooking/internal/persistence/SeatBookingPostgresIT.java)、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java)、[HTTP 冒烟](../infra/ecs/demo-smoke.py)；[验证记录](task-reports/2026-11-23-M1-A-座位预约.md) | 待验收 |
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-04/28（M2、M3 来源） | [M1 限制端口](../src/main/java/org/roomreservation/seatbooking/SeatRestrictionPort.java)及[实现](../src/main/java/org/roomreservation/seatbooking/internal/persistence/JdbcSeatRestrictions.java)：同事务施加/解除来源、取消冲突预约、入队通知；报修遇超时未签到先补做违约 | [跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java)：报修/终审施加、验收/撤单只解除本来源、已取消预约不恢复；[联调记录](task-reports/2026-12-10-第二次Review联调与部署.md) | 待验收 |
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-04/28（管理限制） | 按开放计划和座位注销时间重验，撤销计划保留既有取消结果 | [管理 HTTP 集成测试](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-26 | M2 终审经 M1 端口取消冲突的未来预约并通知；待审不占座 | [跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) `finalApproval…` | 待验收 |
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-05 | Web「签到与预约记录 → 用此座位重新预约」，沿用现有搜索与提交校验（按当前规则重验） | 无专门自动测试；[V1 验收记录](task-reports/V1-预约与管理验收.md) 描述的浏览器流程，待人工验收 | 待验收 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-09/10/30/32 | [签到与超时核心](../src/main/java/org/roomreservation/seatbooking/internal/application/BookingLifecycle.java)；[签到服务](../src/main/java/org/roomreservation/seatbooking/internal/application/CheckInService.java)已接入数据库与 D 教室日码 | [9 项 M1 单元测试](../src/test/java/org/roomreservation/seatbooking/internal/application/BookingLifecycleTest.java)、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) `defaultApiUsesThePublishedCode…`、[HTTP 冒烟](../infra/ecs/demo-smoke.py) | 待验收 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-07/08/33/34 | [开始前 15 分钟与开始后 10 分钟站内提醒](../src/main/java/org/roomreservation/seatbooking/internal/persistence/JdbcBookingReminders.java)；提醒失败不影响超时取消；学生查看本人违约 | [HTTP 冒烟](../infra/ecs/demo-smoke.py)（两次提醒）、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java)（仅见本人违约）；提醒没有专门的集成测试 | 待验收 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-31 | 超时取消后释放座位，剩余整点时段可再约 | 尚无针对该场景的测试 | 开发中 |
| [BP-03](business/02_BP-03_空间与座位维护_V1.md)：AC-11/13 | 登记教室与座位、院系归属、首位管理员及插座筛选 | [管理 HTTP 集成测试](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-03](business/02_BP-03_空间与座位维护_V1.md)：AC-12 | 关闭、恢复、单座注销与跨模块处置 | [管理 HTTP 集成测试](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-03](business/02_BP-03_空间与座位维护_V1.md)：AC-14 | [按授权的预约明细与运营统计](../src/main/java/org/roomreservation/platform/internal/persistence/JdbcRoomOperations.java)，Web「空间与权限管理 → 教室运营」 | [跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) `retirementPreservesPagedStatistics…` | 待验收 |
| [BP-05](business/04_BP-05_系统配置与权限_V1.md)：AC-15/16 | 时长上限、角色和教室授权、审批权限交接 | [管理 HTTP 集成测试](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-05](business/04_BP-05_系统配置与权限_V1.md)：AC-36 | 即时或未来调整开放时间，冲突处置和撤销 | [管理 HTTP 集成测试](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-06](business/05_BP-06_整教室申请审批_V1.md)：AC-17～18、29 | [M2 后端服务](../src/main/java/org/roomreservation/roomapplication/RoomApplications.java)经[真实适配器](../src/main/java/org/roomreservation/workflow/RoomApplicationAdapters.java)接入 D、M3、M1；[HTTP 入口](../src/main/java/org/roomreservation/web/RoomApplicationController.java) | [PostgreSQL 集成测试](../src/test/java/org/roomreservation/roomapplication/internal/RoomApplicationIT.java)、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java)、[交接记录](task-reports/m2-room-application.md) | 待验收 |
| [BP-06](business/05_BP-06_整教室申请审批_V1.md)：AC-19（报修） | M3 教室报修在同一事务撤销待审、取消未来批准，M2 解除本来源 | [跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-06](business/05_BP-06_整教室申请审批_V1.md)：AC-19（管理计划） | 撤销待审、取消冲突批准并释放对应来源 | [管理 HTTP 集成测试](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-20 | 工单提交、按资源防重、查询、派单和进度历史；D 授权与审计已接入；[HTTP 入口](../src/main/java/org/roomreservation/web/RepairController.java) | [领域、PostgreSQL 测试](task-reports/m3-bp07-work-orders.md)、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java) | 待验收 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-21 | 事务内 M1 限制与取消、M2 申请处置及当前使用重验，经[真实适配器](../src/main/java/org/roomreservation/workflow/MaintenanceAdapters.java)接入 | [事务回滚测试](task-reports/m3-bp07-work-orders.md)、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java)（教室/座位报修） | 待验收 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-22 | 撤单、通过、退回重派及评价，按本单请求解除来源 | [领域与 PostgreSQL 测试](task-reports/m3-bp07-work-orders.md)、[跨模块 HTTP 联调](../src/test/java/org/roomreservation/workflow/CrossModuleHttpIT.java)（验收通过、撤单解除） | 待验收 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-23 | 72 小时扫描、每轮一次升级、事务内入队 | [时间边界、重派及 PostgreSQL 测试](task-reports/m3-bp07-work-orders.md)、[RepairServiceIT](../src/test/java/org/roomreservation/maintenance/internal/RepairServiceIT.java) `completingAtDeadline…` | 待验收 |

## 第二次 Review 联调证据

以下证据使用预置资源、演示账号和独立 PostgreSQL。状态仍需模块负责人按完整 AC 验收。

| 涉及场景 | Review 环境验证 | 证据 |
|---|---|---|
| BP-01，AC-01/04/06/25/26/28 | 可约查询、提交时冲突保护、终审取消冲突预约、仅释放指定维修来源 | [HTTP 冒烟](../infra/ecs/demo-smoke.py) |
| BP-02，AC-09/10/32/34 | 签到窗口、错误编码、越权访问拒绝、超时及违约 | [HTTP 冒烟](../infra/ecs/demo-smoke.py) |
| BP-06，AC-18/29 | 两级审批、重复审批、终审对个人预约的影响 | [HTTP 冒烟](../infra/ecs/demo-smoke.py) |
| BP-07，AC-20/21/22 | 按资源限制、保护正在使用的预约、取消整室批准、维修验收及消息 | [HTTP 冒烟](../infra/ecs/demo-smoke.py) |

状态使用“未开发、开发中、待验收、已通过、阻塞”。一行内若各 AC 进度不同，就拆行，不把未完成内容从索引删除。实现列指向代码或接口，证据列指向测试结果、联调记录或人工验收记录；仅写“已测试”不算证据。业务结果变更先按[协作流程](../CONTRIBUTING.md)更新决策、BP/AC 和基线，再调整本索引。
