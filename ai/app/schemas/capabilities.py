"""能力清单模型（E.2-A3）。

用途：把"计划中 / 已实现"的能力显式列出来，避免调用方靠猜测判断可用性。
`implemented` 必须反映运行期事实（例如 T6 provider 是否已配置）。
"""

from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field


class CapabilityItem(BaseModel):
    """单个能力条目。"""

    model_config = ConfigDict(extra="forbid")

    name: str = Field(description="能力标识，稳定字符串")
    implemented: bool = Field(
        strict=True,
        description="当前是否可用；必须反映运行期事实。strict=True：拒绝 \"false\" 等字符串",
    )
    note: str = Field(description="补充说明（为什么未实现 / 依赖什么）")


class CapabilitiesResponse(BaseModel):
    """能力清单响应。"""

    model_config = ConfigDict(extra="forbid")

    api_version: str = Field(description="当前 API 版本前缀")
    items: list[CapabilityItem] = Field(description="能力条目列表")
