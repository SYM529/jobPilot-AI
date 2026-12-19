"""T6 语义审查内部路由（阶段 D 第 7 项 Verifier）。

`POST /api/v1/verification/semantic`

**边界**：

- 请求只含材料类型、生成正文与被引用事实原文；不含证据定位/身份/未引用事实；
- 响应只有审查结论与问题列表，**没有正文回写通道**；
- 真实模型未配置 → 503 + 9003（NOT_CONFIGURED），绝不返回 CLEAN 冒充通过；
- provider 输出违约 → 502 + 9005（fail-closed）。

**鉴权**：沿用内部 HMAC（验签 → 时间窗 → nonce），未配置密钥时一律拒绝。

**日志**：只记录材料类型、正文长度、事实条数，不记录正文或事实原文。
"""

from __future__ import annotations

import logging

from fastapi import APIRouter, Request
from pydantic import ValidationError

from app.core.errors import CODE_INVALID_ARGUMENT, HttpError
from app.core.internal_auth import verify_and_consume
from app.schemas.verification import (
    SemanticIssue as SemanticIssueModel,
    SemanticReviewRequest,
    SemanticReviewResponse,
)
from app.services import provider_factory, semantic_reviewer

logger = logging.getLogger(__name__)

router = APIRouter(tags=["verification"])

#: 业务码：真实语义审查模型未配置（与内部鉴权失败 9002 区分）。
CODE_MODEL_NOT_CONFIGURED = 9003

#: 业务码：审查方输出违反契约。
CODE_MODEL_INVALID_REVIEW = 9005

#: 业务码：BYOK 用户密钥被服务商拒绝（E.24-A §5.6）。
CODE_CREDENTIAL_AUTH_FAILED = 9006

#: 业务码：BYOK 凭据结构非法或基地址不被允许。
CODE_CREDENTIAL_REJECTED = 9007


@router.post(
    "/verification/semantic",
    response_model=SemanticReviewResponse,
    response_model_by_alias=True,
    summary="T6 语义审查（只返回审查结论）",
    description=(
        "输入材料类型、生成正文与引用事实原文，返回 CLEAN/MINOR_ISSUES/MUST_FIX/UNCERTAIN "
        "及问题明细。不返回、不改写正文。真实模型 NOT_CONFIGURED 时返回 503（业务码 9003）。"
        "要求内部 HMAC 签名。"
    ),
)
async def semantic_review(request: Request) -> SemanticReviewResponse:
    body = await request.body()
    # ① 先验签（含时间窗与 nonce）；任何失败在业务解析前拒绝
    verify_and_consume(request.headers, request.method, request.url.path, body)

    # ② 严格结构校验（extra=forbid：偷偷夹带新字段直接 422）
    try:
        payload = SemanticReviewRequest.model_validate_json(body)
    except ValidationError as error:
        raise HttpError(
            status_code=422,
            code=CODE_INVALID_ARGUMENT,
            message="请求参数校验失败",
            details=[
                {
                    "field": ".".join(
                        str(part) for part in item.get("loc", ()) if part != "body"
                    ),
                    "reason": str(item.get("msg", "取值不合法")),
                }
                for item in error.errors()
            ],
        ) from None

    # ③ 只记录非敏感元数据（不记录正文/事实原文）
    logger.info(
        "semantic review: kind=%s content_len=%d facts=%d",
        payload.kind,
        len(payload.content),
        len(payload.facts),
    )

    # ④ 语义审查（未配置 → 503 NOT_CONFIGURED；输出违约 → 502）
    #   BYOK：携带 credential 时优先使用用户自己的模型；密钥被拒 → 9006，地址非法 → 9007。
    try:
        result = semantic_reviewer.review(
            payload.kind,
            payload.content,
            [(fact.claim_id, fact.claim_text) for fact in payload.facts],
            credential=payload.credential,
        )
    except semantic_reviewer.ModelNotConfigured as error:
        raise HttpError(
            status_code=503,
            code=CODE_MODEL_NOT_CONFIGURED,
            message=str(error),
        ) from None
    except provider_factory.CredentialRejected as error:
        raise HttpError(
            status_code=422,
            code=CODE_CREDENTIAL_REJECTED,
            message=str(error),
        ) from None
    except provider_factory.ProviderAuthFailed as error:
        raise HttpError(
            status_code=422,
            code=CODE_CREDENTIAL_AUTH_FAILED,
            message=str(error),
        ) from None
    except semantic_reviewer.InvalidReview as error:
        logger.warning("semantic review rejected: %s", error)
        raise HttpError(
            status_code=502,
            code=CODE_MODEL_INVALID_REVIEW,
            message="语义审查输出不满足契约（已拒绝）",
        ) from None

    return SemanticReviewResponse(
        reviewer_id=semantic_reviewer.REVIEWER_ID,
        model_status=semantic_reviewer.model_status(),
        mode="LLM",
        status=result.status,
        issues=[
            SemanticIssueModel(
                location=issue.location,
                problem=issue.problem,
                severity=issue.severity,
                fix=issue.fix,
            )
            for issue in result.issues
        ],
        note=result.note,
    )
