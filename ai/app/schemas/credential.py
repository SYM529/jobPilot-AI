"""用户自带模型凭据（BYOK，E.24-A）。

凭据由 Spring Boot 解密后放进<b>已被 HMAC 签名的请求体</b>里，
本服务只在本次请求内存中使用，用完即弃：

- 不写日志、不写入任何文件或缓存、不进入全局状态；
- `api_key` 用 :class:`pydantic.SecretStr` 承载，`repr()` / 日志自动脱敏；
- `extra="forbid"`：夹带未知字段直接 422，避免契约漂移。
"""

from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field, SecretStr


def _camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(word.capitalize() for word in rest)


class AiCredential(BaseModel):
    """单次调用使用的模型凭据。"""

    model_config = ConfigDict(
        alias_generator=_camel, populate_by_name=True, extra="forbid"
    )

    provider: str = Field(default="openai_compatible", min_length=1, max_length=32)
    base_url: str = Field(min_length=1, max_length=512)
    model: str = Field(min_length=1, max_length=128)
    api_key: SecretStr = Field(min_length=1, max_length=512)

    def secret_value(self) -> str:
        return self.api_key.get_secret_value()
