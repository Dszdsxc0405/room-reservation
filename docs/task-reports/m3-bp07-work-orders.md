# M3 报修、维修与验收后端交接

- 负责人为成员 D，角色为 M3 实现。
- 对应 BP-07 AC-20～23，关联 BP-01 AC-04/28 与 BP-06 AC-17～19。
- 拟提交标题为「feat：实现 BP-07 报修、维修与验收后端核心」。

## 改动与验证

- [公开接口](../../src/main/java/org/roomreservation/maintenance/MaintenancePort.java)覆盖报修、派单、维修、验收、撤单和评价。事务内调用 M1/M2，按工单解除限制，重复提交返回首次结果。72 小时升级按维修轮次去重，通知通过 D 的站内消息入队。
- [Flyway V6](../../src/main/resources/db/migration/V6__m3_repair_order.sql)保存工单和操作历史，按教室和座位分别约束活动工单唯一性。Java 21 和 PostgreSQL 17.12 独立空库完成迁移。
- [领域测试](../../src/test/java/org/roomreservation/maintenance/internal/domain/RepairOrderTest.java)与[数据库测试](../../src/test/java/org/roomreservation/maintenance/internal/RepairServiceIT.java)覆盖权限拒绝、并发重复上报、重放、跨模块异常后的本地回滚、当前使用保护、解除来源与定时升级。曾在临时副本移除首次派单防覆盖条件，只有对应断言失败，恢复后通过。
- 在专用 PostgreSQL 测试库运行 `./mvnw.cmd -B -ntp -Pdb-integration -Dtest.database.name=rr_m3_test verify`。19 项常规测试和 14 项集成测试全部通过，零跳过。M3 包含其中 6 项领域测试和 5 项数据库测试。

## 待联调及评审

- M1 的真实限制、取消与违约处置，M2 的真实整室处置，D 的正式授权与审计适配仍待接入。数据库测试使用真实 M3 存储和 D 通知入队，并替换尚无公开实现的端口。Web 入口待 API 契约确认。
- 提供全部适配器后通过 `room-reservation.m3.enabled=true` 启用。缺少依赖时应保持关闭。复核迁移顺序时保留 M1/M2 的 V4 冲突记录，V6 为本分支候选编号。
- 2026-12-08，成员 D（WANZHE2003）确认本次 M3 后端核心可以提交。跨模块联调仍待验收。

## 2026-12-10 修复 PR #5 的 Maven 下载

- 提交标题为「fix：修复 PR #5 的 Maven 下载限流问题」。上次 CI 从 Maven Central 下载安装包时连续收到 HTTP 429。Wrapper 改用 Apache 官方归档，并校验 Maven 3.9.16 安装包的 SHA-256。
- Windows 和 Git Bash 的 Wrapper 均在空缓存下成功下载并启动。Java 21 和独立 PostgreSQL 空库完成 5 个迁移；配置站内通知测试库后运行 Maven 的 db-integration 验证，21 项常规测试和 22 项集成测试全部通过，零跳过。
- 成员 D（WANZHE2003）授权检查通过后提交至现有 PR。远端 CI 和非作者评审由 PR 单独记录。
