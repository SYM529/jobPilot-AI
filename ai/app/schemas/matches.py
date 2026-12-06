"""匹配相关请求/响应模型（E.4-A）。

字段统一使用 snake_case 定义、camelCase 序列化（与 Spring 侧 Jackson 默认命名一致），
避免两侧各写一层映射。`extra="forbid"` 保证契约漂移立刻暴露。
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


RequirementCategory = Literal[
    "skill", "experience", "education", "location", "responsibility", "other"
]
RequirementLevel = Literal["required", "preferred", "unspecified"]


class ExtractRequirementsRequest(_CamelModel):
    """职位要求提取请求。"""

    jd_text: str = Field(min_length=1, max_length=200_000, description="职位描述全文")
    job_title: str | None = Field(default=None, max_length=255, description="职位名称（可选）")


class RequirementItem(_CamelModel):
    """单条职位要求。

    `raw_text` 与 `start_offset`/`end_offset` 必须指向输入原文的逐字片段，
    调用方据此回溯原文，不依赖模型复述。
    """

    requirement_id: str
    category: RequirementCategory
    level: RequirementLevel
    raw_text: str
    normalized_text: str
    keywords: list[str] = Field(default_factory=list)
    years_required: int | None = None
    education_level: str | None = None
    start_offset: int = Field(ge=0)
    end_offset: int = Field(ge=0)
    uncertain: bool = False


class ExtractRequirementsResponse(_CamelModel):
    """职位要求提取响应。"""

    extractor_version: str
    requirements: list[RequirementItem]
    uncertain_count: int = Field(ge=0)
