"""后端 ↔ AI 服务的信任边界（E.2-A3）。

本模块只定义**边界约束与失败语义**；可执行的 HMAC 校验实现在
``app.core.internal_auth``（验签 → 时间窗 → nonce，任何失败一律拒绝）。
``require_verified_internal_caller`` 仍保留为"无条件拒绝"的占位，
用于明确表达"没有可信凭据时不得继续"。

内部 HMAC 实现必须同时满足以下四条（缺一不可）：

1. **AI 服务不得信任客户端提供的 `userId`** —— 客户端可任意伪造该字段；
2. **只有经过 Spring Boot 验证的内部请求才能携带可信用户身份**；
3. **必须先验证签名，再校验时间戳与 nonce，最后才消费 nonce**；
   顺序颠倒（先写 nonce 再验签）会让攻击者用无效签名消耗 nonce 空间，
   造成合法请求被拒（拒绝服务），且无法追溯；
4. **校验失败一律拒绝**，不得降级为"可信但只读"或"匿名但可继续"。
"""

from __future__ import annotations

from typing import NoReturn


class InternalCallerNotVerified(RuntimeError):
    """内部调用方身份未被验证。

    调用方收到该异常时应视为**鉴权未实现**，而不是"验证通过"。
    """


def require_verified_internal_caller() -> NoReturn:
    """内部调用鉴权占位。

    当前阶段没有任何合法的内部调用凭据，因此**永远抛出**。

    :raises InternalCallerNotVerified: 总是抛出
    """
    raise InternalCallerNotVerified(
        "内部调用鉴权尚未实现：本阶段不接受任何携带 userId 的请求作为可信身份"
    )
