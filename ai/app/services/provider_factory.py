"""OpenAI 兼容 provider 工厂与地址校验（E.24-A §6.2 / §7.5）。

与 Spring 侧 :class:`BaseUrlPolicy` 是<b>两道独立防线</b>：任一侧被绕过，
另一侧仍会拒绝内网/非公网地址。任何"信任上游已校验"的假设都不成立。

provider 工厂按<b>请求</b>构造，不使用模块级单例——这是 BYOK 与旧实现的关键区别：
旧实现的全局 `_provider` 会把 A 用户的密钥留在内存里服务 B 用户。
"""

from __future__ import annotations

import ipaddress
import json
import socket
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass

from app.core.config import settings
from app.schemas.credential import AiCredential


class CredentialRejected(Exception):
    """凭据结构非法或基地址不被允许（→ 9007）。"""


class ProviderAuthFailed(Exception):
    """provider 返回 401/403：密钥无效或无权限（→ 9006）。"""


class ProviderCallFailed(Exception):
    """provider 不可达、超时或返回非 2xx（不含鉴权失败）。"""


@dataclass(frozen=True)
class ProviderConfig:
    """已校验的 provider 配置（明文 key 仅存于此对象，生命周期限本次请求）。"""

    base_url: str
    model: str
    api_key: str
    timeout_seconds: float
    max_output_tokens: int

    def __repr__(self) -> str:  # 防止误打日志泄露
        return f"ProviderConfig(base_url={self.base_url!r}, model={self.model!r}, api_key=<withheld>)"


def validate_base_url(raw_base_url: str) -> str:
    """校验并规范化基地址；不允许时抛 :class:`CredentialRejected`。"""
    if not raw_base_url or not raw_base_url.strip():
        raise CredentialRejected("模型服务地址不能为空")
    candidate = raw_base_url.strip()
    parsed = urllib.parse.urlparse(candidate)
    scheme = (parsed.scheme or "").lower()
    allow_http = bool(getattr(settings, "credential_allow_http", False))
    if scheme != "https" and not (scheme == "http" and allow_http):
        raise CredentialRejected("模型服务地址仅允许 HTTPS")
    host = parsed.hostname
    if not host:
        raise CredentialRejected("模型服务地址缺少主机名")
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise CredentialRejected("模型服务地址不得包含账号、查询串或片段")
    # allow_http 是"仅本地开发"开关：同时放开环回/私网，便于本机 mock 或本地模型；
    # 生产必须 false，此时只允许公网 https。
    if not allow_http and not _is_public_host(host):
        raise CredentialRejected("模型服务地址必须是公网地址")
    return candidate.rstrip("/")


def _is_public_host(host: str) -> bool:
    try:
        infos = socket.getaddrinfo(host, None)
    except (socket.gaierror, UnicodeError):
        return False
    if not infos:
        return False
    for info in infos:
        address_text = info[4][0]
        try:
            address = ipaddress.ip_address(address_text)
        except ValueError:
            return False
        if (
            address.is_private
            or address.is_loopback
            or address.is_link_local
            or address.is_multicast
            or address.is_reserved
            or address.is_unspecified
        ):
            return False
    return True


def config_from_credential(credential: AiCredential) -> ProviderConfig:
    """把请求携带的凭据转为已校验的 provider 配置。"""
    if credential.provider != "openai_compatible":
        raise CredentialRejected("当前仅支持 OpenAI 兼容协议的模型服务商")
    return ProviderConfig(
        base_url=validate_base_url(credential.base_url),
        model=credential.model.strip(),
        api_key=credential.secret_value(),
        timeout_seconds=settings.semantic_timeout_seconds,
        max_output_tokens=settings.semantic_max_output_tokens,
    )


def config_from_env() -> ProviderConfig | None:
    """环境（平台）配置；未配置或不完整时返回 None。"""
    if (settings.semantic_provider or "none").strip().lower() != "openai_compatible":
        return None
    base_url = (settings.semantic_base_url or "").strip().rstrip("/")
    model = (settings.semantic_model or "").strip()
    if not base_url or not model:
        return None
    return ProviderConfig(
        base_url=base_url,
        model=model,
        api_key=(
            settings.semantic_api_key.get_secret_value()
            if settings.semantic_api_key is not None
            else ""
        ),
        timeout_seconds=settings.semantic_timeout_seconds,
        max_output_tokens=settings.semantic_max_output_tokens,
    )


def chat_completions(
    config: ProviderConfig,
    messages: list[dict[str, str]],
    temperature: float = 0,
    max_tokens: int | None = None,
) -> str:
    """调用 OpenAI 兼容 Chat Completions，返回首条 message 文本。

    :raises ProviderAuthFailed: 401/403
    :raises ProviderCallFailed: 其它网络/HTTP/结构错误（不回显响应原文，避免夹带密钥）
    """
    url = config.base_url + "/chat/completions"
    body = {
        "model": config.model,
        "temperature": temperature,
        "max_tokens": max_tokens or config.max_output_tokens,
        "messages": messages,
    }
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if config.api_key:
        headers["Authorization"] = f"Bearer {config.api_key}"
    request = urllib.request.Request(url, data=payload, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=config.timeout_seconds) as response:
            raw = response.read().decode("utf-8")
    except urllib.error.HTTPError as error:
        status = error.code
        error.close()
        if status in (401, 403):
            raise ProviderAuthFailed("模型服务商拒绝了该密钥（鉴权失败）") from None
        raise ProviderCallFailed(f"模型服务商返回 HTTP {status}") from None
    except Exception as error:  # noqa: BLE001 - 统一归类，不泄露底层细节
        raise ProviderCallFailed(f"模型服务商调用失败：{type(error).__name__}") from None

    try:
        parsed = json.loads(raw)
        choices = parsed.get("choices") or []
        message = choices[0].get("message") if choices else None
        text = message.get("content") if isinstance(message, dict) else None
    except (ValueError, AttributeError, IndexError, TypeError):
        raise ProviderCallFailed("模型服务商响应结构非法") from None
    if not isinstance(text, str):
        raise ProviderCallFailed("模型服务商响应缺少内容") from None
    return text
