"""健康快照服务（E.2-A3）。

职责单一：把"进程自身状态"组装成响应模型。
不探测数据库、不调用其它服务、不读磁盘指标——任何"看起来更全"的探测
都会让 liveness 变成 dependency readiness，属于范围扩张。
"""

from __future__ import annotations

from datetime import datetime, timezone

from app.core.config import settings
from app.schemas.health import ApiHealthResponse, LegacyHealthResponse


def utc_now_iso() -> str:
    """返回 UTC ISO-8601 字符串，统一以 Z 结尾。

    显式替换 `+00:00` 而不是依赖序列化器的实现细节，
    避免不同 pydantic 版本产生两种时间格式。
    """
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def legacy_health() -> LegacyHealthResponse:
    """既有 `/health` 的载荷：仅进程存活。"""
    return LegacyHealthResponse(status="ok", service=settings.app_name, env=settings.app_env)


def api_health() -> ApiHealthResponse:
    """`/api/v1/health` 的载荷：仅进程存活 + 采样时刻。"""
    return ApiHealthResponse(status="ok", service=settings.app_name, time=utc_now_iso())
