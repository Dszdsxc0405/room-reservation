# 需求与验收追踪

> 本文只追踪实现与验证，不重写业务规则。业务结果以[需求基线 V1](business/07_需求基线_V1.md)、[业务决策记录](business/08_业务决策记录_V1.md)及各 BP/AC 为准；[领域词典](domain.md)和[模块规则](README.md)帮助开发者理解术语与边界。

BP-02 的签到与超时状态转换已有单元测试，尚无数据库适配、定时入口及跨模块联调，因此仍为“开发中”。M2 整室申请及审批已进入开发验证，跨模块正式适配和人工验收待完成。后续填入可复查的测试或人工验收证据；未完成条目保留在表中。

| 流程与 AC | 实现 | 验证证据 | 状态 |
|---|---|---|---|
| [BP-01](business/00_BP-01_查询并预约_V1.md)：AC-01～06、24～28、35 | — | — | 未开发 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-09/10/30/32 | [签到与超时核心](../src/main/java/org/roomreservation/seatbooking/internal/application/BookingLifecycle.java)；数据库与 D 接口待接入 | [9 项 M1 单元测试](../src/test/java/org/roomreservation/seatbooking/internal/application/BookingLifecycleTest.java)；`./mvnw -B -ntp verify`（2026-11-20，包迁移后重跑） | 开发中 |
| [BP-02](business/01_BP-02_签到提醒与未签到处置_V1.md)：AC-07/08/31/33/34 | — | — | 未开发 |
| [BP-03](business/02_BP-03_空间与座位维护_V1.md)：AC-11～14 | — | — | 未开发 |
| [BP-05](business/04_BP-05_系统配置与权限_V1.md)：AC-15～16、36 | — | — | 未开发 |
| [BP-06](business/05_BP-06_整教室申请审批_V1.md)：AC-17～19、29 | [M2 后端服务](../src/main/java/org/roomreservation/roomapplication/RoomApplications.java)与 A、E、M3 模拟适配 | [PostgreSQL 集成测试](../src/test/java/org/roomreservation/roomapplication/internal/RoomApplicationIT.java)和[交接记录](task-reports/m2-room-application.md) | 开发中 |
| [BP-07](business/06_BP-07_报修维修验收_V1.md)：AC-20～23 | — | — | 未开发 |

状态使用“未开发、开发中、待验收、已通过、阻塞”。一行内若各 AC 进度不同，就拆行，不把未完成内容从索引删除。实现列指向代码或接口，证据列指向测试结果、联调记录或人工验收记录；仅写“已测试”不算证据。业务结果变更先按[协作流程](../CONTRIBUTING.md)更新决策、BP/AC 和基线，再调整本索引。
