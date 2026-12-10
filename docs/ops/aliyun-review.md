# 阿里云香港 Review 部署

香港 ECS 上的 `rr-test` 运行 Spring Boot 和独立 PostgreSQL。前端与 API 都部署在 `/room-reservation/`，Compose 仅发布回环端口 `127.0.0.1:18080`。现有 Nginx HTTPS 站点通过单独的 `/etc/nginx/snippets/room-reservation-review.conf` 路由到应用。邀请链接凭据保存在服务器配置中，查阅和轮换应通过服务器管理连接。

## 构建与部署

CI 的 `RR_WEB_BASE=/room-reservation/` 由 Vite 用于生成网页资源和 API 路径。打包脚本记录 `web-base`，部署脚本使用同一路径设置 Spring Boot 的 context path 并核对就绪状态。默认打包路径和本机演示路径仍是 `/`。

在独立库中运行后端与前端检查后，CI 用同一份发布包在临时 Compose 环境执行 Flyway 和 HTTP 冒烟。已合入 `main` 的提交通过这一步后，GitHub Actions 才会经主机密钥校验的 SSH 连接部署到目标主机。

- ECS 部署账号须能运行 Docker Compose。配置文件是部署账号下的 `~/.local/share/room-reservation/rr-test/review.env`，权限为 `0600`。使用独立数据库密码，设置 `RR_HTTP_PORT=18080` 与 `RR_SESSION_COOKIE_SECURE=true`。
- 让有权限的仓库管理员配置 GitHub 的 `aliyun-review` 环境并限制到 `main`，设置 `ECS_HOST`、`ECS_USER`、可选的 `ECS_SSH_PORT`，以及 `ECS_SSH_KEY`、`ECS_KNOWN_HOSTS`。联通确认后设置仓库变量 `ECS_REVIEW_DEPLOY_ENABLED=true`。
- 每次发布检查 Flyway 历史、容器健康、反代首页与前端文件、演示账号登录以及网页的 `/release.txt`。后一项应与该次部署的提交 SHA 一致。
