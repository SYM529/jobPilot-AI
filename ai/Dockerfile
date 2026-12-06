# JobPilot AI 服务运行时镜像（E.0-E）
# 依赖由 requirements.lock（精确固定版本）在镜像内安装，绝不复制宿主机 .venv。
FROM python:3.12-slim

# PYTHONUNBUFFERED=1       日志即时输出
# PYTHONDONTWRITEBYTECODE=1 容器内不生成 __pycache__
# PYTHONUTF8=1 / LANG=C.UTF-8  UTF-8 默认编码（O-1）
# TZ=UTC                   与 ADR-003 一致
ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUTF8=1 \
    LANG=C.UTF-8 \
    TZ=UTC

# 非 root 运行（固定 UID/GID）
RUN groupadd --gid 10001 app \
 && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app

WORKDIR /app

# 仅按 lock 安装；不升级 pip（自带 pip 足够，避免引入未固定版本、保持可复现）
COPY requirements.txt requirements.lock ./
RUN pip install --no-cache-dir -r requirements.lock

COPY --chown=app:app app ./app

USER 10001
EXPOSE 8000

# 端口由 CMD 指定（config.py 的 service_port 当前为声明未消费字段）
# 必须监听 0.0.0.0，否则容器外不可达
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
