# 华为云 ECS 第二次 Review 部署

> 华为云环境已停用。当前香港 ECS 与流水线配置见[阿里云部署手册](aliyun-review.md)。

Review 环境使用 Web 演示账号、预置资源和可推进的演示时间，业务命令调用 M1、M2、M3 和 D 的实现并写入独立 PostgreSQL。部署为 Compose 项目 `rr-test`，应用绑定 ECS 的 `127.0.0.1`，数据库留在 Compose 网络。用 SSH 隧道访问隔离环境。页面流程见[网页演示验收路径](../task-reports/web-acceptance-demo.md#浏览器验收路径)。

## 从提交到部署

1. 分支提交或 PR 触发后端与 Web 检查。后端在临时 PostgreSQL 上执行 Maven `verify -Pdb-integration`，Web 执行 Vitest、类型检查、lint 和构建。
2. 发布检查打包已检查的 JAR 和网页，生成文件校验和与版本标识。使用新 Compose 项目和空库执行 Flyway，随后用实际 HTTP 验证预约、签到、两级审批、报修和消息投递。
3. 主分支提交的发布检查通过后，GitHub 托管运行器下载同次运行的发布包，经校验过主机密钥的 SSH 传到 ECS。PR 作业只使用临时数据库和容器。
4. ECS 获取部署锁，检查配置并通过 `pg_dump` 备份数据库，以 `pg_restore -l` 检查归档目录可读。暂停旧应用，运行发布 JAR 自带的 Flyway 迁移，并打印版本与结果。迁移成功后启动应用，核对页面、就绪状态、认证入口和提交 SHA。
5. 迁移失败时部署退出。先根据 Flyway 输出修正原因，再重跑；旧服务已暂停时，由负责人核对数据库兼容性后决定恢复方式。备份目录清单检查与隔离恢复演练分别留证。应用回退使用已留存的发布包，数据库回退需商定并验证恢复方案。

## 配置 ECS

华东-上海一的实际主机访问 Docker Hub 超时。Compose 使用 Docker 官方发布至 Amazon ECR Public 的 [PostgreSQL](https://gallery.ecr.aws/docker/library/postgres) 和 [Eclipse Temurin](https://gallery.ecr.aws/docker/library/eclipse-temurin) 镜像并固定摘要。新的主机需能访问该仓库，已下载的同摘要镜像可直接复用。

- 使用已有 Docker Engine、Compose v2（支持 `up --wait`）、`bash`、`curl`、`flock` 与 `sha256sum` 的 Linux 主机。部署账号需可运行 Docker，并可从 GitHub 托管运行器通过 SSH 访问。核对安全组、SSH 权限、镜像拉取、磁盘空间与已有端口占用。
- 将 [配置示例](../../infra/ecs/review.env.example) 复制为部署账号下的 `~/.local/share/room-reservation/rr-test/review.env`，设置为 `0600`。生成独立的随机 `RR_DB_PASSWORD`；保留默认端口 `18080` 或设置一个空闲端口。首启后使用同一数据库卷时，应通过 PostgreSQL 正式变更账号密码并同步配置。
- 在 GitHub 仓库创建 `huawei-review` 环境，限制为主分支。设置环境变量 `ECS_HOST`、`ECS_USER` 和可选的 `ECS_SSH_PORT`，设置环境密钥 `ECS_SSH_KEY` 和 `ECS_KNOWN_HOSTS`。部署 SSH 私钥单独生成，限定给专用部署账号。主机公钥通过华为云控制台或已验证的管理连接获取；非 22 端口用 `[主机]:端口` 写 `known_hosts`。
- 连接和目标核对完成后，设置仓库变量 `ECS_REVIEW_DEPLOY_ENABLED=true`，让主分支的下一次正常 CI 运行触发部署。初次部署日志应显示 schema 迁移和 `Release <SHA> ready`。

## Review 现场检查

从有 SSH 权限的本机建立隧道，浏览器访问 `http://127.0.0.1:18080/`。

```sh
ssh -N -L 18080:127.0.0.1:18080 <登录用户>@<ECS地址>
```

`/actuator/health/readiness` 应为 `UP`，`/release.txt` 应与 CI 中的提交 SHA 一致。演示先打开 GitHub 运行记录的后端、Web、发布检查与部署四个作业，再在网页走一遍预约与签到、整室终审取消个人预约、报修与验收。自动 HTTP 脚本在独立空库上执行，会产生业务记录并推进演示时钟。部署服务器的默认起始时间在每次应用启动时重置为当天 09:50，演示者共享时钟和数据。正式身份源、管理配置和生产发布需另行验收。
