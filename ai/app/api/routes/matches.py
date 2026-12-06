"""匹配相关内部路由（E.4-A）。

**只做职位要求提取**，不做匹配打分：

- 匹配需要简历事实与证据（Claim/Evidence 或简历原文），这些数据在 Spring 侧，
  并且属于高度敏感的个人资料；
- 把它们发到 AI 服务意味着多一次跨进程的简历内容传输，与"简历内容不出边界"
  的原则冲突；
- 因此打分留在 Spring（确定性规则、可单元测试），AI 服务只负责它擅长的
  "从 JD 文本产出结构化要求"。

**鉴权**：本路由要求内部 HMAC 签名（见 `app.core.internal_auth`），
未配置密钥时一律拒绝（fail-closed），不会因"没配好"而放行匿名调用。
"""

from __future__ import annotations

from fastapi import APIRouter, Request
from pydantic import ValidationError

from app.core.internal_auth import verify_and_consume
from app.core.errors import CODE_INVALID_ARGUMENT, HttpError
from app.schemas.matches import ExtractRequirementsRequest, ExtractRequirementsResponse, RequirementItem
from app.services import requirement_extractor

router = APIRouter(tags=["matches"])


def _item(requirement: requirement_extractor.Requirement) -> RequirementItem:
    return RequirementItem(
        requirement_id=requirement.requirement_id,
        category=requirement.category,  # type: ignore[arg-type]
        level=requirement.level,  # type: ignore[arg-type]
        raw_text=requirement.raw_text,
        normalized_text=requirement.normalized_text,
        keywords=requirement.keywords,
        years_required=requirement.years_required,
        education_level=requirement.education_level,
        start_offset=requirement.start_offset,
        end_offset=requirement.end_offset,
        uncertain=requirement.uncertain,
    )


@router.post(
    "/matches/requirements",
    response_model=ExtractRequirementsResponse,
    response_model_by_alias=True,
    summary="从职位描述提取结构化要求",
    description=(
        "确定性规则提取（非大模型）：返回逐条要求及其原文片段与偏移。"
        "要求内部 HMAC 签名，未配置密钥时拒绝。"
    ),
)
async def extract_requirements(request: Request) -> ExtractRequirementsResponse:
    body = await request.body()
    # 先验签（含时间窗与 nonce），任何失败都在此处拒绝——不进入业务解析
    verify_and_consume(request.headers, request.method, request.url.path, body)

    try:
        payload = ExtractRequirementsRequest.model_validate_json(body)
    except ValidationError as error:
        # 只回传字段路径与原因，不回显正文
        raise HttpError(
            status_code=422,
            code=CODE_INVALID_ARGUMENT,
            message="请求参数校验失败",
            details=[
                {
                    "field": ".".join(str(part) for part in item.get("loc", ()) if part != "body"),
                    "reason": str(item.get("msg", "取值不合法")),
                }
                for item in error.errors()
            ],
        ) from None

    requirements = requirement_extractor.extract(payload.jd_text)
    return ExtractRequirementsResponse(
        extractor_version=requirement_extractor.EXTRACTOR_VERSION,
        requirements=[_item(requirement) for requirement in requirements],
        uncertain_count=sum(1 for requirement in requirements if requirement.uncertain),
    )
