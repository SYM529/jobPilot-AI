# JobPilot 后端运行时镜像（E.0-E）
# 单阶段方案：复制宿主机已构建的 Spring Boot 可执行 JAR，不在镜像内执行 Maven 构建。
# 前置条件：先在 server/ 执行 `.\mvnw.cmd -B clean package` 生成 target/jobpilot-server-0.0.1-SNAPSHOT.jar。
#
# 基础镜像必须是 eclipse-temurin:17-jre（非 alpine 变体）：
#   Compose 的 healthcheck 使用 `bash -c 'exec 3<>/dev/tcp/...'`，依赖 /bin/bash；
#   alpine 变体只有 BusyBox ash/sh，会导致健康检查永久失败。
FROM eclipse-temurin:17-jre

# ADR-003 / API 约定：容器时区固定 UTC
ENV TZ=UTC

# 非 root 运行（固定 UID/GID 便于挂载与审计）
RUN groupadd --gid 10001 app \
 && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app

WORKDIR /app

# 运行期可写目录：简历原件存储默认 app.resume.storage-root=var/resumes。
# 容器以 UID 10001 运行，/app 属 root，必须先由 root 创建并授权，否则上传会 503。
RUN mkdir -p /app/var && chown app:app /app/var

# 相对 ./server 构建上下文；仅复制唯一运行产物
COPY --chown=app:app target/jobpilot-server-0.0.1-SNAPSHOT.jar /app/app.jar

USER 10001
EXPOSE 8080

# exec 数组形式：java 作为 PID 1 直接接收 SIGTERM，触发 Spring Boot 优雅停机
# -Dfile.encoding=UTF-8：与 pom 的 sourceEncoding/surefire argLine 保持 UTF-8 一致（O-1）
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
