"""FastAPI 应用入口（E.2-A3）。

结构约定：
- 业务路由统一挂在 `/api/v1`（由 `app.api.router.api_router` 提供）；
- 既有 `/health` 保留，字段与语义不变（status/service/env）；
- 全局错误处理器在此安装，保证错误结构稳定。

已提供文档文本解析、简历候选事实抽取、岗位需求抽取、匹配与材料生成、
语义审查等内部能力；未配置的模型能力如实返回 NOT_CONFIGURED，
不伪装成功（能力状态见 `/api/v1/capabilities`）。
"""

from fastapi import FastAPI

from app.api.router import api_router
from app.core.config import settings
from app.core.errors import install_error_handlers
from app.core.logging_config import configure_logging
from app.schemas.health import LegacyHealthResponse
from app.services import semantic_reviewer
from app.services.health_service import legacy_health

# P2-2：应用与 uvicorn 日志统一为 JSON 行（幂等；不改变 health/业务语义）。
configure_logging(settings.app_name, settings.log_level)

# 按环境变量装配 T6 provider；未配置时保持 NOT_CONFIGURED（fail-closed）。
semantic_reviewer.configure_from_env()

app = FastAPI(
    title=settings.app_name,
    version="0.0.0",
    description=(
        "JobPilot AI service（E.2-A 基础设施）。"
        "提供文档解析、事实抽取、语义审查等内部能力；"
        "未配置的模型能力如实返回 NOT_CONFIGURED，不伪装成功。"
    ),
)

install_error_handlers(app)
app.include_router(api_router)


@app.get("/health", tags=["ops"], response_model=LegacyHealthResponse)
def health() -> LegacyHealthResponse:
    """存活探针：仅反映进程可用，不代表依赖就绪。

    保留既有路径与字段（status/service/env）以免破坏已有探活配置。
    """
    return legacy_health()
