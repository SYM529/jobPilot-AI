"""内部调用 HMAC 鉴权（E.4-A）。

本模块把 `trust.py` 里写死的四条约束**落实为可执行的验证**：

1. **不信任客户端提供的 `userId`** —— 该值只有在签名覆盖范围内才被接受，
   签名覆盖意味着只有持密钥的调用方（Spring Boot 内部服务）能构造出来；
2. 只有经过验证的内部请求才能携带可信用户身份；
3. **顺序：验签 → 时间窗 → nonce 记录**（先验签再写 nonce，
   否则攻击者可用无效签名耗尽 nonce 空间，把合法请求挤掉）；
4. 任何失败一律拒绝，不降级为"匿名但可继续"。

签名原文（UTF-8，字段以 ``\\n`` 分隔，末尾无换行）::

    METHOD
    PATH
    TIMESTAMP
    NONCE
    SHA256_HEX(body)
    USER_ID

- ``METHOD`` 大写；``PATH`` 不含查询串；``TIMESTAMP`` 为 Unix 秒（十进制）；
- ``SHA256_HEX`` 为请求体的 SHA-256 小写十六进制；
- 签名使用 HMAC-SHA256，输出小写十六进制。

未配置密钥或显式关闭时，**任何**内部调用都被拒绝（fail-closed）——
这是 `settings.internal_hmac_enabled=False` 的唯一正确语义。
"""

from __future__ import annotations

import hashlib
import hmac
import threading
import time
from dataclasses import dataclass
from typing import Mapping

from app.core.config import settings
from app.core.trust import InternalCallerNotVerified

HEADER_TIMESTAMP = "x-jobpilot-timestamp"
HEADER_NONCE = "x-jobpilot-nonce"
HEADER_USER_ID = "x-jobpilot-user-id"
HEADER_SIGNATURE = "x-jobpilot-signature"

#: nonce 保留时长（秒）：与时间窗一致，保证"窗口内的重放"一定被识别。
_NONCE_TTL_SECONDS = 600

#: nonce 表容量上限：超出即拒绝写入（宁可拒绝也不无界增长）。
_MAX_NONCES = 20_000

_lock = threading.Lock()

_nonces: dict[str, float] = {}


@dataclass(frozen=True)
class InternalCaller:
    """已通过验证的内部调用方。"""

    user_id: int


def canonical_string(
    method: str, path: str, timestamp: str, nonce: str, body: bytes, user_id: str
) -> str:
    """构造签名原文。字段顺序与契约一一对应，不可调整。"""
    body_digest = hashlib.sha256(body or b"").hexdigest()
    return "\n".join([method.upper(), path, timestamp, nonce, body_digest, user_id])


def sign(
    secret: str, method: str, path: str, timestamp: str, nonce: str, body: bytes, user_id: str
) -> str:
    """计算签名（本模块只在测试与排障时使用；生产签名方是 Spring Boot）。"""
    payload = canonical_string(method, path, timestamp, nonce, body, user_id).encode("utf-8")
    return hmac.new(secret.encode("utf-8"), payload, hashlib.sha256).hexdigest()


def _header(headers: Mapping[str, str], name: str) -> str:
    value = headers.get(name)
    if value is None or value.strip() == "":
        raise InternalCallerNotVerified(f"缺少内部调用凭据：{name}")
    return value.strip()


def _consume_nonce(nonce: str, now: float) -> None:
    """记录 nonce；已存在即判定重放。**只在验签与时间窗都通过后调用。**"""
    with _lock:
        for key, expiry in list(_nonces.items()):
            if expiry <= now:
                del _nonces[key]
        if nonce in _nonces:
            raise InternalCallerNotVerified("内部调用 nonce 已被使用（疑似重放）")
        if len(_nonces) >= _MAX_NONCES:
            raise InternalCallerNotVerified("内部调用 nonce 表已满，拒绝新请求")
        _nonces[nonce] = now + _NONCE_TTL_SECONDS


def reset_nonces_for_tests() -> None:
    """清空 nonce 表（仅供测试使用）。"""
    with _lock:
        _nonces.clear()


def verify_and_consume(
    headers: Mapping[str, str], method: str, path: str, body: bytes
) -> InternalCaller:
    """验证内部调用并返回可信身份。

    :raises InternalCallerNotVerified: 任一环节失败（含未配置密钥）
    """
    if not settings.internal_hmac_enabled:
        raise InternalCallerNotVerified("内部 HMAC 鉴权未启用，拒绝全部内部调用")
    secret = settings.internal_hmac_secret
    if secret is None or secret.get_secret_value() == "":
        raise InternalCallerNotVerified("内部 HMAC 密钥未配置，拒绝全部内部调用")

    timestamp = _header(headers, HEADER_TIMESTAMP)
    nonce = _header(headers, HEADER_NONCE)
    user_id_text = _header(headers, HEADER_USER_ID)
    signature = _header(headers, HEADER_SIGNATURE).lower()

    # ① 先验签：无效签名不消耗任何 nonce
    expected = sign(
        secret.get_secret_value(), method, path, timestamp, nonce, body, user_id_text
    )
    if not hmac.compare_digest(expected, signature):
        raise InternalCallerNotVerified("内部调用签名无效")

    # ② 再验时间窗
    try:
        issued_at = int(timestamp)
    except ValueError:
        raise InternalCallerNotVerified("内部调用时间戳格式非法") from None
    now = time.time()
    if abs(now - issued_at) > settings.internal_hmac_max_skew_seconds:
        raise InternalCallerNotVerified("内部调用时间戳超出允许窗口")

    # ③ 验签与时间窗都通过后才记录 nonce（防重放）
    _consume_nonce(nonce, now)

    try:
        user_id = int(user_id_text)
    except ValueError:
        raise InternalCallerNotVerified("内部调用用户标识格式非法") from None
    if user_id <= 0:
        raise InternalCallerNotVerified("内部调用用户标识必须为正整数")
    return InternalCaller(user_id=user_id)
