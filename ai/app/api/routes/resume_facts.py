"""简历事实抽取内部路由（E.5-C）。

**职责与边界**：

- 只做"从已解析简历文本产出候选事实"，不做任何 Claim/证据写库——
  事实库写入、逐字校验、候选审核全部在 Spring 侧完成；
- **鉴权**：要求内部 HMAC 签名（``app.core.internal_auth``），
  userId 只能来自签名覆盖范围，不信任客户端自行传入；
  未配置密钥时一律拒绝（fail-closed）；
- **模型边界**：当前实现是确定性规则抽取器；真实模型能力为
  ``NOT_CONFIGURED``，本路由不会把简历正文发送到任何外部服务。
"""

from __future__ import annotations

from fastapi import APIRouter, Request
from pydantic import ValidationError

from app.core.errors import CODE_INVALID_ARGUMENT, HttpError
from app.core.internal_auth import verify_and_consume
from app.schemas.resume_facts import (
    ExtractResumeFactsRequest,
    ExtractResumeFactsResponse,
    ResumeFactItem,
)
from app.services import resume_fact_extractor

router = APIRouter(tags=["resumes"])


def _item(candidate: resume_fact_extractor.ResumeFactCandidate) -> ResumeFactItem:
    return ResumeFactItem(
        category=candidate.category,  # type: ignore[arg-type]
        fact_text=candidate.fact_text,
        evidence_text=candidate.evidence_text,
        start_offset=candidate.start_offset,
        end_offset=candidate.end_offset,
        paragraph=candidate.paragraph,
        page=candidate.page,
    )


@router.post(
    "/resumes/facts/extract",
    response_model=ExtractResumeFactsResponse,
    response_model_by_alias=True,
    summary="从已解析的简历文本抽取候选事实",
    description=(
        "确定性规则抽取（非大模型；真实模型 NOT_CONFIGURED）。"
        "返回候选事实及其原文片段与偏移、段落定位；不写库、不调外部模型。"
        "要求内部 HMAC 签名，未配置密钥时拒绝。"
    ),
)
async def extract_resume_facts(request: Request) -> ExtractResumeFactsResponse:
    body = await request.body()
    # 先验签（含时间窗与 nonce），任何失败都在此处拒绝——不进入业务解析
    verify_and_consume(request.headers, request.method, request.url.path, body)

    try:
        payload = ExtractResumeFactsRequest.model_validate_json(body)
    except ValidationError as error:
        # 只回传字段路径与原因，不回显简历正文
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

    candidates = resume_fact_extractor.extract(payload.resume_text)
    return ExtractResumeFactsResponse(
        extractor_version=resume_fact_extractor.EXTRACTOR_VERSION,
        model_status=resume_fact_extractor.MODEL_STATUS,
        real_model=False,
        candidates=[_item(candidate) for candidate in candidates],
        unlocatable=[],
    )
