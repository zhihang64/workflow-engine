# 10 · Docker 化部署与配置外置手册

> 定位：把 workflow-engine 从「本机 `mvn spring-boot:run` + `npm run dev`」升级为「一台机器一条命令起来的完整生产部署」。
> 本篇记录**实际落地并验证过的**部署方案（3 容器实测全绿，含一次完整业务链路 + 一次真实拦截）。

---

## 1. 这套部署解决什么问题

| 学生项目常见状态 | 本仓库目标状态（本次落地） |
| --- | --- |
| 换台机器要装 JDK + Maven + Node + MySQL，手改 yml 里的 IP/口令 | 一条 `docker compose up -d --build`，机器上只需 Docker |
| 口令、数据库地址、API Key 硬编码在 yml / 代码里 | 全部走环境变量，镜像里零密钥，换环境只改 `.env` |
| 前后端两个端口，靠 Vite 代理 / CORS 桥接 | 生产由 Nginx 同源托管前端 + 反代 `/api`，天然无跨域 |
| 进程挂了没人管 | `restart: unless-stopped` + `HEALTHCHECK` + `depends_on: service_healthy` |
| 日志糊在控制台，出问题抓不到 | 日志落盘到宿主机 `./logs/`，`docker logs` 也可查 |
| 构建过程把 `target/` `node_modules/` 一起塞进镜像 | `.dockerignore` 排除，镜像从 ~800MB 压到 172MB（后端） |

---

## 2. 交付物清单（本次新增/改动的文件）

```
workflow-engine/
├── Dockerfile                     # 后端镜像（两阶段：maven 构建 → JRE 运行，非 root）
├── .dockerignore                  # 排除 target/ docs/ web/ 等，缩小构建上下文
├── docker-compose.yml             # 三服务编排：mysql / backend / frontend，wfnet 网络
├── .env.example                   # 环境变量样例（复制成 .env 使用，.env 不入库）
├── src/main/resources/
│   └── application-prod.yml       # 【新增】生产 profile：全环境变量化 + 生产连接池 + 日志落盘
└── web/
    ├── Dockerfile                 # 前端镜像（两阶段：node 构建 → nginx 托管静态 + 反代）
    ├── .dockerignore
    └── nginx.conf                 # 前端路由 fallback + /api 反代 + SSE 关闭缓冲
```

---

## 3. 架构：三个容器怎么连

```
                       宿主机
 ┌──────────────────────────────────────────────────────────┐
 │  :80 ─────────► [wf-frontend]  Nginx                       │
 │                   ├─ /              → /usr/share/nginx/html (Vue dist)
 │                   └─ /api/**, /actuator/**  ──proxy_pass──┐ │
 │  :9190(回环) ──► [wf-backend] Spring Boot (:9190) ◄────────┘ │
 │                   └─ DB_HOST=mysql ──► [wf-mysql] MySQL8 (:3306)│
 │  :3307(回环) ──►  [wf-mysql] 仅调试用，不对外                   │
 └──────────────────────────────────────────────────────────┘
        全部在自定义桥接网络 wfnet 内，容器间用「服务名」互访
```

关键点：
- **前端是唯一对外入口（80）**。后端 9190 和 MySQL 3306 都只绑 `127.0.0.1`（回环），不对公网暴露 —— 生产安全基线。
- 前端 Nginx 把 `/api/**` 反代到 `http://backend:9190`（`backend` 是 compose 服务名，走 wfnet 内部 DNS），于是**前后端同源**，`CorsConfig` 在生产其实用不上了（保留给开发期 5173 用）。
- **SSE 必须关 Nginx 缓冲**（`proxy_buffering off`），否则执行看板的实时事件会被攒住、前端看不到进度。

---

## 4. 配置外置：哪些值能改、从哪改

所有环境相关的值都在 `application-prod.yml` 用 `${ENV:默认值}` 占位，由 `docker-compose.yml` 的 `environment` 注入：

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `DB_PASSWORD` | `1234` | MySQL root 口令，**生产必须改** |
| `DB_NAME` | `workflow_engine` | 库名 |
| `DB_HOST` / `DB_PORT` | `mysql` / `3306` | compose 里指向 mysql 服务名，容器内 DNS |
| `DB_POOL_MAX` / `DB_POOL_MIN` | `20` / `4` | HikariCP 连接池，按并发调 |
| `WEB_PORT` | `80` | 前端对外端口（宿主机端口冲突时改这个） |
| `LLM_BASE_URL` | `https://api.deepseek.com` | OpenAI 兼容端点 |
| `LLM_API_KEY` | 空 | 空则走 stub 占位模型，可演示全流程 |
| `LLM_DEFAULT_MODEL` | `deepseek-chat` | 默认模型名 |
| `LOG_FILE` | `/app/logs/workflow-engine.log` | 容器内日志路径 |

**改配置的正确姿势**：
1. `cp .env.example .env`
2. 编辑 `.env` 填真实口令/Key
3. `docker compose up -d`（改了 environment 会自动重建相关容器）

> 也可以运行时在「大模型设置」页热切模型，**不用改 `.env`、不用重启**（M7 能力）。

---

## 5. 一键部署步骤（照抄即可）

### 5.1 前置：装 Docker Desktop（Windows）或 docker + docker compose（Linux）

Windows 上如果拉不动镜像，见第 7 节日志坑「镜像拉取失败」。

### 5.2 启动

```bash
cd D:/project/workflow-engine     # 项目根目录（有 docker-compose.yml 的地方）

cp .env.example .env              # 首次：造环境文件（可按需改口令）
docker compose up -d --build      # 构建镜像 + 后台启动三容器
docker compose ps                 # 看状态，三个都应 (healthy)
```

### 5.3 验证（本篇实测通过的检查点）

```bash
# ① 后端健康
curl http://127.0.0.1:9190/actuator/health
#   → {"status":"UP", ...}

# ② 前端首页（Nginx 托管的 Vue 站点）
curl -I http://127.0.0.1/
#   → HTTP/1.1 200 OK，页面 title = Workflow Engine · 可视化编排

# ③ 前后端同源（Nginx 反代打通）
curl http://127.0.0.1/api/workflows
#   → []（空列表，说明 /api 已正确转发到后端）

# ④ 数据库 5 张表已自动建好（schema.sql 由 mysql 容器初始化执行）
docker exec wf-mysql mysql -uroot -p1234 -N \
  -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='workflow_engine';"
#   → 5
```

浏览器打开 `http://localhost` 即可用完整管理台。

### 5.4 常用运维命令

```bash
docker compose logs -f backend      # 跟后端日志
docker compose restart backend      # 重启后端
docker compose up -d --build        # 改代码后重建
docker compose down                 # 停（保留数据卷）
docker compose down -v              # 停并删数据（谨慎！）
```

---

## 6. 镜像设计要点（面试可讲）

### 6.1 后端两阶段构建

```dockerfile
FROM maven:3.9-eclipse-temurin-21 AS build   # 阶段1：带 Maven 的 JDK 镜像里打包
RUN mvn -B -q dependency:go-offline           # 先解析依赖（单独一层，pom 不变则复用缓存）
COPY src ./src
RUN mvn -B -q clean package -DskipTests       # 打 jar（跳过测试，测试在 CI 跑）
FROM eclipse-temurin:21-jre                   # 阶段2：只带 JRE 的精简镜像
COPY --from=build /build/target/*.jar /app/app.jar
```
- **为什么两阶段**：最终镜像不带 Maven、不带源码、不带依赖 jar，体积从 ~800MB → **172MB**。
- **为什么要 `dependency:go-offline` 单独一层**：源码天天改，依赖很少改。把依赖解析和源码编译拆成两层，改代码时依赖层命中缓存，构建从 2.5 分钟降到几秒（实测第 6 层 8.5s）。
- **为什么非 root 运行**：`useradd -r app` + `USER app`，容器逃逸攻击面更小。
- **为什么 exec 形式 ENTRYPOINT**：`exec java ...` 让 JVM 成为 PID 1，`docker stop` 的 SIGTERM 能直达 JVM，触发 Spring 优雅关闭。

### 6.2 前端两阶段构建

```dockerfile
FROM node:20-alpine AS build      # 阶段1：npm ci + npm run build 出 dist
FROM nginx:1.27-alpine            # 阶段2：把 dist 交给 Nginx
COPY --from=build /build/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
```

### 6.3 编排的三道保险

```yaml
depends_on:
  mysql: { condition: service_healthy }   # 保险1：MySQL 健康了才起后端
healthcheck:                              # 保险2：每个容器自报健康
  test: ["CMD","wget","-qO-","http://127.0.0.1:9190/actuator/health"]
restart: unless-stopped                   # 保险3：进程挂了自动拉起
```

---

## 7. 踩坑与排障（真实踩过的）

### 7.1 镜像拉取失败：`failed to request ... EOF` / `connection refused`

**现象**：`docker pull` 或 `docker compose up --build` 从 `registry-1.docker.io` 拉镜像超时、EOF。

**根因链（本机实测）**：
1. 本机网络用 Clash 类代理（`127.0.0.1:7890`），DNS 是 fake-IP 模式，`registry-1.docker.io` 解析到 `198.18.x.x` 私有段；
2. Docker Desktop 默认**不读** Windows 应用的代理，走自己的 `http.docker.internal:3128` 网关，直连不通；
3. `daemon.json` 里写 `registry-mirrors` 在国内多数镜像源已失效，且 Desktop 有时读不到（`docker info --format '{{.RegistryConfig.Mirrors}}'` 返回 `[]`）。

**解决**：把 Windows 系统代理打开并指向 `127.0.0.1:7890`，Docker Desktop 会跟随系统代理：
```powershell
$reg = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings"
Set-ItemProperty $reg ProxyEnable 1
Set-ItemProperty $reg ProxyServer "127.0.0.1:7890"
# 重启 Docker Desktop 使其重读系统代理，再 docker pull 即可
```
验证：`docker pull hello-world` 成功即通。

### 7.2 `bind: An attempt was made to access a socket in a way forbidden` / 端口占用

**根因**：宿主机 3306 已被本机 MySQL 占用（`netstat -ano | findstr :3306` 能看到 PID）。

**解决**：compose 里 MySQL 端口映射改成 `127.0.0.1:3307:3306`（**容器内仍是 3306**，只改宿主机侧映射），后端通过 `DB_HOST=mysql DB_PORT=3306` 走容器内网，不受影响。

### 7.3 Nginx 起来了但刷新页面 404

**根因**：Vue Router 用 history 模式，`/workflows/1/edit` 这种路径 Nginx 找不到实体文件。

**解决**：`nginx.conf` 里 `location / { try_files $uri $uri/ /index.html; }`，所有未知路径 fallback 到 index.html 交给前端路由。

### 7.4 前端收不到 SSE 事件（执行看板不动）

**根因**：Nginx 默认 `proxy_buffering on`，会把 SSE 的流攒在缓冲区。

**解决**：`/api/` location 里 `proxy_buffering off; proxy_read_timeout 3600s;`。

### 7.5 `application-prod.yml` 改了没生效

**检查**：`docker logs wf-backend | grep profile` 应打印 `The following 1 profile is active: "prod"`。若没有，说明 `SPRING_PROFILES_ACTIVE` 没注入（compose 里 environment 遗漏，或本地手工 `java -jar` 忘了加 `--spring.profiles.active=prod`）。

---

## 8. 与开发环境的区别（一张表看懂）

| 维度 | 开发（本机） | 生产（Docker） |
| --- | --- | --- |
| 后端启动 | `mvn -o spring-boot:run`（9190） | `java -jar app.jar --spring.profiles.active=prod`（容器 9190） |
| 前端启动 | `npm run dev`（Vite 5173） | Nginx 托管 dist（容器 80） |
| 前端→后端 | Vite proxy `/api → 9190` | Nginx proxy_pass `/api → backend:9190` |
| 配置来源 | `application.yml`（明文默认值） | `application-prod.yml` + 环境变量 |
| SQL 日志 | `StdOutImpl`（打印 SQL） | `NoLoggingImpl`（关掉） |
| 数据库 | 本机 MySQL 3306 | 容器 MySQL 8.0（数据卷持久化） |
| 日志 | 控制台 | `./logs/workflow-engine.log` + `docker logs` |

> 开发期的 `CorsConfig`（放行 5173）在生产环境因为同源而不再被跨域请求触发，但**保留无害**，且方便本地 5173 直连 9190 调试。

---

## 9. 本次实测结果（可写进简历的硬数据）

| 验证项 | 结果 |
| --- | --- |
| 镜像构建 | 后端 **172MB** / 前端 **21.1MB**（两阶段瘦身生效） |
| 容器状态 | mysql / backend / frontend **全部 healthy** |
| 后端健康检查 | `/actuator/health` → `status: UP`（db / diskSpace / ping 全 UP） |
| 前端首页 | HTTP 200，title 正确渲染 |
| 前后端同源 | `/api/workflows` → `[]`（反代打通） |
| 建表 | schema.sql 自动执行，5 张表就绪 |
| **完整业务链路** | 创建 workflow → 发布 → 执行 **SUCCESS** → 三节点全 SUCCESS → 删除有执行记录被 **409 拦截**（code 1004） |
| 资源占用（空载） | mysql 451MB / backend 392MB / frontend 18MB |
| 启动耗时 | 后端 4.6 秒起来 |

---

## 10. 面试可讲点（3 句话版）

> 1. **两阶段构建 + 层缓存**：后端镜像从 800MB 压到 172MB，依赖层单独缓存让日常重建从分钟级到秒级。
> 2. **配置全外置 + 同源部署**：镜像零密钥，一条 compose 起三容器，Nginx 同源反代消除 CORS，SSE 单独关缓冲。
> 3. **可靠性三件套**：`service_healthy` 依赖门控 + 容器 HEALTHCHECK + `restart: unless-stopped`，且实测跑通创建→发布→执行→拦截的完整业务闭环。

---

*版本记录：2026-11-08 首次落地并实测通过（Docker 29.6.1 / Compose v5.3.0）。*
