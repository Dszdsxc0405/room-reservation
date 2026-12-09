# M2 整室申请与两级审批交接

## 范围

成员 C 的后端流程对应 BP-06 AC-17～19、29。M2 校验申请人的角色和院系范围、用途、学校自然日、整点时段以及 E 提供的开放状态和整室时长上限。教室管理员初审通过后，系统管理员终审。每级截止取进入该级后 48 小时与使用开始时间中的较早值。定时任务扫到期申请，审批、查询和撤回也在处理前检查截止时间。

待审申请允许重叠。终审先重验资格、开放时间、报修和同教室的批准记录，再请求 A 完成全室限制和冲突个人预约处置。数据库排斥约束保护同一教室的批准区间，区间按左闭右开处理。审批、撤回、超时和受影响安排的处置都写入 M2 状态历史，审批结果及自动撤销等通知经现有 D 站内消息接口入队。

## 接口与模拟

- 调用方注入 [RoomApplications](../../src/main/java/org/roomreservation/roomapplication/RoomApplications.java)，由接入层传入已认证用户。以申请 UUID 提交和查询，审批人可按教室和阶段查询待办，审批时显式传入所处理的阶段。相同申请 UUID 重试返回当前申请状态。
- E 接入 [Policy](../../src/main/java/org/roomreservation/roomapplication/RoomApplicationDependencies.java)，提供身份、院系、教室、开放配置及当前审批授权。状态变更时，在调用事务内保持身份、授权、资源和配置的读锁至提交。
- A 接入同一文件的 `Seats`，提供 M1 的教室独占锁，按申请来源施加与解除限制。施加时在同一事务中核对占用、取消冲突的未来个人预约并安排通知。锁应可在同一事务内重入，`operationId + stepId` 用于写入去重。限制解除以申请 ID 识别来源。
- M3 提供 `Repairs` 的教室和座位报修事实。D 保存开放计划、M3 提交教室报修时，由可信工作流在同一事务中调用 `invalidate`。工作流须先取得 M1 教室锁，再写计划或工单并请求 M2 处置。按实际受影响的连续时段调用，多个不连续时段可在同一事务内按各自稳定操作 UUID 提交。重复 UUID 与相同负载返回原变更清单。
- M3 在进入维修前可在同一事务中用 `activeUntil` 查询正在使用的整室批准何时结束。
- 模拟运行需连接专用 PostgreSQL，并设置 `SPRING_PROFILES_ACTIVE=m2-demo`、`ROOM_RESERVATION_M2_ENABLED=true`。默认关闭 M2 Bean，正式接入时提供 A、E、M3 适配器并移除模拟 profile。Flyway V7 只定义 M2 数据表，排在上游 M1 V4 和 M3 V6 之后。
- 模拟教室包括 `demo-campus`、`demo-dept`、`demo-repair`、`demo-seat-repair`，开放时段为学校本地 08:00–22:00，整室时长上限 8 小时。模拟身份为 `demo-student`、`demo-other-student`、`demo-staff`、`demo-room-admin`、`demo-system-admin`。模拟 A 通过 M1 的 RoomBookingLock 取得教室独占锁，限制、释放和冲突取消请求记录在日志里。模拟 M3 静态返回教室或座位报修事实。

## 验证与验收

配置 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD` 和 `TEST_DATABASE_NAME` 指向专用数据库，再执行 `./mvnw -B -ntp -Pdb-integration verify`。添加 `-Dit.test=RoomApplicationIT` 可单独运行 M2 集成测试，测试会启用模拟 profile 并通过 Spring Bean 调用申请、初审和终审。其他场景包括资格和当前权限重验、48 小时及使用开始边界、撤回、并发终审、A 失败、撤销重放和关闭时保留当前使用。

2026-12-07 使用 Java 21 和 PostgreSQL 17.10 验证。Flyway 从空库成功迁移至 V4，后端验证通过 29 项测试，其中 7 项为 M2 集成测试，无失败或跳过。Windows 验证时将 `jdk.net.unixdomain.tmpdir` 指向本机短路径，解决 Tomcat 启动时的本地套接字错误。

正式 A、E、M3 适配器及联合锁顺序待模块负责人联调。Web 登录与页面接入由后续工作消费 Java 接口。交接提交标题建议为「feat：实现 M2 整室申请与两级审批」。人工验收人待登记。

## PR #4 修订

同步上游后保留 BP-01、BP-06、BP-07 的追踪条目。M2 使用 V7，兼容已采用 M1 V4 和 M3 V6 的环境。新增 M1 真实 JDBC 座位预约与 M2 终审的并发测试，验证 M2 等待同教室的 M1 预约事务结束后再完成终审。该用例验证共享锁，M1 限制生效和冲突预约取消尚需正式适配器联调。
