# 需求与验收追踪

> 本文只追踪实现与验证，不重写业务规则。业务结果以[需求基线 V1](business/07_需求基线_V1.md)、[业务决策记录](business/08_业务决策记录_V1.md)及各 BP/AC 为准；[领域词典](domain.md)和[模块规则](README.md)帮助开发者理解术语与边界。

下表记录各项实现和验证进度。后续填入可复查的测试或人工验收证据，未完成条目继续保留。

| 流程与 AC | 实现 | 验证证据 | 状态 |
|---|---|---|---|
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-01～06、24～28、35 | — | — | 未开发 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-09/10/30/32 | [签到与超时核心](../src/main/java/org/roomreservation/seatbooking/internal/application/BookingLifecycle.java)；数据库与 D 接口待接入 | [9 项 M1 单元测试](../src/test/java/org/roomreservation/seatbooking/internal/application/BookingLifecycleTest.java)；`./mvnw -B -ntp verify`（2026-11-20，包迁移后重跑） | 开发中 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-07/08/31/33/34 | — | — | 未开发 |
| [BP-03](business/02_BP-03_空间与座位维护_V1.md)：AC-11～14 | — | — | 未开发 |
| [BP-05](business/04_BP-05_系统配置与权限_V1.md)：AC-15～16、36 | — | — | 未开发 |
| [BP-06](business/05_BP-06_整教室申请审批_V1.md)：AC-17～19、29 | — | — | 未开发 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-20 | 工单提交、按资源防重、查询、派单和进度历史 | [领域、PostgreSQL 测试与待联调项](task-reports/m3-bp07-work-orders.md) | 开发中 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-21 | 事务内申请限制、教室申请处置和当前使用重验，实际 M1/M2/D 适配器待复核并接入 | [事务回滚、座位报修和保护使用场景](task-reports/m3-bp07-work-orders.md) | 开发中 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-22 | 撤单、通过、退回重派及评价，按本单请求解除来源 | [领域与 PostgreSQL 测试](task-reports/m3-bp07-work-orders.md) | 开发中 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-23 | 72 小时扫描、每轮一次升级、事务内入队 | [时间边界、重派及 PostgreSQL 测试](task-reports/m3-bp07-work-orders.md) | 开发中 |

状态使用“未开发、开发中、待验收、已通过、阻塞”。一行内若各 AC 进度不同，就拆行，不把未完成内容从索引删除。实现列指向代码或接口，证据列指向测试结果、联调记录或人工验收记录；仅写“已测试”不算证据。业务结果变更先按[协作流程](../CONTRIBUTING.md)更新决策、BP/AC 和基线，再调整本索引。
