"""版本化健康检查路由（E.2-A3）。"""

from __future__ import annotations

from fastapi import APIRouter

from app.core.errors import FeatureNotImplemented
from app.schemas.health import ApiHealthResponse
from app.services.health_service import api_health

router = APIRouter(tags=["ops"])


@router.get(
    "/health",
    response_model=ApiHealthResponse,
    summary="AI 服务存活检查",
    description="仅反映进程自身可处理请求；不探测数据库、不调用其它服务。",
)
def health() -> ApiHealthResponse:
    return api_health()


@router.get(
    "/ready",
    summary="就绪检查（尚未实现）",
    description=(
        "本阶段没有可如实判定的依赖就绪条件，因此显式返回 501，"
        "而不是返回虚假的 READY。"
    ),
    responses={501: {"description": "就绪检查尚未实现"}},
)
def ready() -> None:
    raise FeatureNotImplemented("readiness", "就绪检查尚未实现：当前不判定任何依赖状态")
