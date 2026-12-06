"""结构化材料生成请求/响应模型（E.6-B1-c）。

口径（与 Spring `MaterialGenerator.Selection` 契约一一对应）：

- 请求只含**受控上下文**（材料类型）与服务端准入的 Claim 元数据
  （claimId + category）——**不接收简历正文、Claim 原文或任何个人事实文本**，
  从数据层面保证"不为生成而把简历内容送出边界"；
- 响应只含 **Claim ID 有序集合**（`orderedClaimIds`）——不存在 content /
  bullet 文本 / 自由文本字段，最终正文由 Spring 服务端组装；
- `extra="forbid"`：契约漂移（尤其是偷偷夹带 `content`、`text` 之类字段）
  立刻 422，而不是被静默忽略。
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


def _camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(word.capitalize() for word in rest)


class _CamelModel(BaseModel):
    model_config = ConfigDict(
        alias_generator=_camel, populate_by_name=True, extra="forbid"
    )


MaterialKind = Literal["resume", "cover", "greeting", "reply"]

SlotCategory = Literal[
    "skill", "experience", "project", "education", "achievement", "certification", "other"
]


class MaterialSlot(_CamelModel):
    """候选事实槽位：只有身份与类别，**不含文本**。"""

    claim_id: str = Field(min_length=1, max_length=128, description="服务端准入的 Claim 版本级 ID")
    category: str = Field(
        default="other",
        max_length=32,
        description="事实类别（服务端标注；未在受控枚举内的归为 other）",
    )


class SelectMaterialsRequest(_CamelModel):
    """结构化选择请求（无正文、无个人事实内容）。"""

    kind: MaterialKind
    slots: list[MaterialSlot] = Field(
        min_length=1, max_length=200, description="服务端准入的事实槽位（至少一个）"
    )


class SelectMaterialsResponse(_CamelModel):
    """结构化选择响应：只有 Claim ID 有序集合。"""

    generator_id: str = Field(min_length=1, max_length=128)
    model_status: str = Field(min_length=1, max_length=64, description="真实模型状态（NOT_CONFIGURED 等）")
    ordered_claim_ids: list[str] = Field(min_length=1, max_length=200)
