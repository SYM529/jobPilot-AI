"""模型连接测试（BYOK，E.24-A §5.4）。

`POST /api/v1/providers/test`

用途：用户在设置页点击"测试连接"时，由 Spring Boot 转调本端点，
用真实 provider 发一次极小请求验证 地址 / 密钥 / 模型名 是否可用。

边界：
- 只返回类别化结论（鉴权失败 / 地址不可达 / 超时 / 模型不存在），
  **不回显 provider 原始错误体**——错误体可能包含密钥片段或内部信息；
- 日志只记录主机名与模型名，不记录密钥；
- 鉴权沿用内部 HMAC，未配置密钥一律拒绝。
"""

from __future__ import annotations

import logging
import time
import urllib.parse

from fastapi import APIRouter, Request
from pydantic import BaseModel, ConfigDict, Field, SecretStr, ValidationError

from app.core.errors import CODE_INVALID_ARGUMENT, HttpError
from app.core.internal_auth import verify_and_consume
from app.schemas.credential import AiCredential
from app.services import provider_factory

logger = logging.getLogger(__name__)

router = APIRouter(tags=["providers"])

CODE_CREDENTIAL_AUTH_FAILED = 9006
CODE_CREDENTIAL_REJECTED = 9007
CODE_PROVIDER_TEST_FAILED = 9008


def _camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(word.capitalize() for word in rest)


class ProviderTestRequest(BaseModel):
    model_config = ConfigDict(
        alias_generator=_camel, populate_by_name=True, extra="forbid"
    )

    provider: str = Field(default="openai_compatible", min_length=1, max_length=32)
    base_url: str = Field(min_length=1, max_length=512)
    model: str = Field(min_length=1, max_length=128)
    api_key: SecretStr = Field(min_length=1, max_length=512)


class ProviderTestResponse(BaseModel):
    model_config = ConfigDict(alias_generator=_camel, populate_by_name=True)

    ok: bool
    latency_ms: int
    model: str
    message: str


@router.post(
    "/providers/test",
    response_model=ProviderTestResponse,
    response_model_by_alias=True,
    summary="模型连接测试（BYOK）",
    description="用请求携带的凭据发起一次最小调用，返回类别化结论；不回显服务商原始错误。",
)
async def test_provider(request: Request) -> ProviderTestResponse:
    body = await request.body()
    verify_and_consume(request.headers, request.method, request.url.path, body)

    try:
        payload = ProviderTestRequest.model_validate_json(body)
    except ValidationError:
        raise HttpError(
            status_code=422, code=CODE_INVALID_ARGUMENT, message="请求参数校验失败"
        ) from None

    try:
        config = provider_factory.config_from_credential(
            AiCredential(
                provider=payload.provider,
                base_url=payload.base_url,
                model=payload.model,
                api_key=payload.api_key,
            )
        )
    except provider_factory.CredentialRejected as error:
        raise HttpError(
            status_code=422, code=CODE_CREDENTIAL_REJECTED, message=str(error)
        ) from None

    host = urllib.parse.urlparse(config.base_url).hostname or "?"
    started = time.monotonic()
    try:
        provider_factory.chat_completions(
            config,
            messages=[
                {"role": "system", "content": "Reply with the single word: ok"},
                {"role": "user", "content": "ping"},
            ],
            max_tokens=8,
        )
    except provider_factory.ProviderAuthFailed:
        logger.info("provider test auth failed: host=%s model=%s", host, config.model)
        raise HttpError(
            status_code=422,
            code=CODE_CREDENTIAL_AUTH_FAILED,
            message="密钥无效或没有该模型的访问权限",
        ) from None
    except provider_factory.ProviderCallFailed as error:
        logger.info("provider test failed: host=%s model=%s reason=%s", host, config.model, error)
        raise HttpError(
            status_code=422,
            code=CODE_PROVIDER_TEST_FAILED,
            message=_classify_failure(str(error)),
        ) from None

    latency_ms = int((time.monotonic() - started) * 1000)
    logger.info("provider test ok: host=%s model=%s latency_ms=%d", host, config.model, latency_ms)
    return ProviderTestResponse(
        ok=True, latency_ms=latency_ms, model=config.model, message="连接正常"
    )


def _classify_failure(detail: str) -> str:
    """把内部错误归类为面向用户的短语，不透传原始响应。"""
    if "TimeoutError" in detail or "timed out" in detail:
        return "连接模型服务超时，请检查地址与网络"
    if "URLError" in detail or "gaierror" in detail or "ConnectionError" in detail:
        return "无法连接模型服务，请检查服务地址"
    if "HTTP 404" in detail:
        return "模型服务地址或模型名不存在（404）"
    if "HTTP 429" in detail:
        return "模型服务商限流或额度不足，请稍后重试"
    if "HTTP 400" in detail:
        return "模型服务拒绝了请求参数，请核对模型名"
    return "模型连接测试失败，请检查地址、密钥与模型名"
