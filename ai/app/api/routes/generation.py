"""结构化材料生成内部路由（E.6-B1-c）。

`POST /api/v1/generation/materials`

**边界（与 E.6-B1-b 契约一致）**：

- 请求只有材料类型与 Claim 元数据（claimId + category），**没有简历正文、
  没有 Claim 原文**——AI 服务不参与事实判定，也不需要看到事实文本；
- 响应只有 `orderedClaimIds`（Claim ID 有序集合），**没有任何正文**——
  最终 content 由 Spring 服务端 `MaterialContentAssembler` 固定骨架组装，
  引用快照由 Spring 从同一份组装结果构造；
- 真实模型未配置 → 503 + 业务码 9003（NOT_CONFIGURED），
  **绝不返回空列表冒充成功**；
- provider 输出违约 → 502 + 业务码 9004（fail-closed）。

**鉴权**：沿用内部 HMAC（验签 → 时间窗 → nonce 顺序见 `internal_auth`），
未配置密钥时一律拒绝（fail-closed）。

**日志**：只记录材料类型与槽位数量，不记录请求体、Claim 原文或任何个人信息。
"""

from __future__ import annotations

import logging

from fastapi import APIRouter, Request
from pydantic import ValidationError

from app.core.errors import CODE_INVALID_ARGUMENT, HttpError
from app.core.internal_auth import verify_and_consume
from app.schemas.generation import SelectMaterialsRequest, SelectMaterialsResponse
from app.services import material_selector

logger = logging.getLogger(__name__)

router = APIRouter(tags=["generation"])

#: 业务码：真实模型未配置（与内部鉴权失败 9002 区分，调用方可准确映射）。
CODE_MODEL_NOT_CONFIGURED = 9003

#: 业务码：生成方输出违反契约（未知/重复 Claim、空选择等）。
CODE_MODEL_INVALID_SELECTION = 9004


@router.post(
    "/generation/materials",
    response_model=SelectMaterialsResponse,
    response_model_by_alias=True,
    summary="结构化材料事实选择（只返回 Claim ID）",
    description=(
        "输入材料类型与服务端准入的 Claim 元数据，返回 Claim ID 有序集合。"
        "不接收、不返回任何正文或个人事实文本；最终材料由 Spring 服务端组装。"
        "真实模型 NOT_CONFIGURED 时返回 503（业务码 9003），不伪装成功。"
        "要求内部 HMAC 签名。"
    ),
)
async def select_materials(request: Request) -> SelectMaterialsResponse:
    body = await request.body()
    # ① 先验签（含时间窗与 nonce）；任何失败在业务解析前拒绝
    verify_and_consume(request.headers, request.method, request.url.path, body)

    # ② 严格结构校验（extra=forbid：夹带 content/text 等字段直接 422）
    try:
        payload = SelectMaterialsRequest.model_validate_json(body)
    except ValidationError as error:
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

    # ③ 只记录非敏感元数据（不记录请求体/Claim 原文）
    logger.info(
        "material selection: kind=%s slots=%d", payload.kind, len(payload.slots)
    )

    # ④ 结构化选择（未配置 → 503 NOT_CONFIGURED；输出违约 → 502）
    try:
        ordered = material_selector.select(
            payload.kind, [slot.claim_id for slot in payload.slots]
        )
    except material_selector.ModelNotConfigured as error:
        raise HttpError(
            status_code=503,
            code=CODE_MODEL_NOT_CONFIGURED,
            message=str(error),
        ) from None
    except material_selector.InvalidSelection as error:
        logger.warning("material selection rejected: %s", error)
        raise HttpError(
            status_code=502,
            code=CODE_MODEL_INVALID_SELECTION,
            message="生成服务输出不满足契约（已拒绝）",
        ) from None

    return SelectMaterialsResponse(
        generator_id=material_selector.GENERATOR_ID,
        model_status=material_selector.model_status(),
        ordered_claim_ids=ordered,
    )
