# ============================================================
# workflow-engine 后端镜像（多阶段构建）
#
# 【为什么两阶段】
#   阶段 1（build）：maven:3.9-eclipse-temurin-21 里跑 mvn package 产出 jar
#   阶段 2（runtime）：只拷 jar 到精简的 eclipse-temurin:21-jre 镜像
#   结果：镜像从「带 maven + JDK 的 ~800MB」压到「只带 JRE 的 ~250MB」，
#   且源码、构建缓存、依赖 jar 都不进最终镜像（更小更安全）。
#
# 【离线友好】依赖层单独缓存：先拷 pom.xml 跑 dependency:go-offline，
#   只要 pom 不变，改源码重建时这层直接复用，不用重新下依赖。
# ============================================================

# ---------- 阶段 1：构建 ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# 先只拷 pom，单独解析依赖（利用 Docker 层缓存）
COPY pom.xml .
# 说明：若本机无网或依赖已缓存在本地仓库，可改用 -o（离线）+ 挂载 settings；
# 镜像内默认可联网构建，CI/生产构建机需能访问 Maven 仓库。
RUN mvn -B -q dependency:go-offline || true

# 再拷源码，执行打包（跳过测试：测试在 CI 阶段已跑，镜像构建不必重复，加快构建）
COPY src ./src
RUN mvn -B -q clean package -DskipTests

# ---------- 阶段 2：运行 ----------
FROM eclipse-temurin:21-jre AS runtime

# 创建非 root 用户运行（生产安全基线：容器不以 root 跑）
RUN groupadd -r app && useradd -r -g app app

WORKDIR /app
# 只拷最终 jar，重命名固定名字，启动脚本无需关心版本号
COPY --from=build /build/target/workflow-engine-*.jar /app/app.jar

# 日志目录（docker-compose 会挂 volume 出来）
RUN mkdir -p /app/logs && chown -R app:app /app
USER app

# 生产 profile 默认开启；JVM 参数可被 docker-compose/运维覆盖
ENV SPRING_PROFILES_ACTIVE=prod \
    TZ=Asia/Shanghai \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC -Duser.timezone=Asia/Shanghai"

EXPOSE 9190

# 容器健康检查：直接打 actuator/health，非 200 视为不健康（docker ps 会显示 unhealthy）
HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
    CMD wget -qO- http://127.0.0.1:9190/actuator/health | grep -q '"status":"UP"' || exit 1

# exec 形式启动，保证 JVM 是 PID 1（信号能正确传递，docker stop 能优雅关闭）
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
