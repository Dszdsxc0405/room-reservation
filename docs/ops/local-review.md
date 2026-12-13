# 第二次 Review 本地演示

本地流水线从一个 Git 提交或当前工作区的源码快照构建 Vue 和 Spring Boot，在独立 PostgreSQL 库上做集成测试。打包、校验文件、执行 Flyway、通过 HTTP 验证四条主流程后，将同一份发布包部署到本机，并为现场演示保留独立数据。

## 准备本机 PostgreSQL

需要 Java 21、符合 Web 要求的 Node.js、Python 3 和 PostgreSQL 15。PostgreSQL 只监听本机。准备三个数据库，使用同一个仅供本项目的数据库角色，角色具有在这些数据库内创建 schema 和迁移所需扩展的权限。每次冒烟使用空库。演示库可保留之前的记录。

```sh
export RR_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/rr_local_test
export RR_SMOKE_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/rr_local_smoke
export RR_DEMO_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/rr_local_demo
export RR_LOCAL_DB_USER=rr_local
```

将本地密码设为 `RR_LOCAL_DB_PASSWORD` 环境变量。在仓库根目录运行以下命令。脚本会把源码复制到独立临时目录，输出阶段日志和发布包的位置。

```sh
bash infra/local/review.sh HEAD
```

`HEAD` 可以替换为包含这套脚本的已验收提交 SHA。提交前用 `bash infra/local/review.sh --working-tree` 演示，日志将版本标记为工作区快照。默认冒烟端口是 18269，现场演示端口是 18270，可分别通过 `RR_LOCAL_SMOKE_PORT` 和 `RR_LOCAL_DEMO_PORT` 调整。

## 验收时展示

1. 在终端展示源码版本、测试日志与发布包校验结果。
2. 查看 `smoke-migration.log` 和 `demo-migration.log`，它们分别记录冒烟库与演示库自动执行迁移的结果。现有迁移从空库应用后应达到 V7。
3. 打开 [本机演示](http://127.0.0.1:18270/) 和 [数据库就绪检查](http://127.0.0.1:18270/actuator/health/readiness)。`/release.txt` 应显示刚构建的提交或工作区快照标识。
4. 使用页面列出的演示账号，密码为 `demo`。按[四条流程](../task-reports/web-acceptance-demo.md#浏览器验收路径)操作。冒烟数据和时钟操作发生在隔离实例中，供现场操作的实例会从学校当天 09:50 启动。
5. 结束演示可对已核对身份的 `demo.pid` 进程发出 `TERM` 信号。数据库保留，下次运行可继续使用。

该环境覆盖 BP-01、BP-02、BP-06 和 BP-07 的演示主线及相关跨模块行为，完整 AC 验收仍以[需求追踪](../requirements.md)为准。
