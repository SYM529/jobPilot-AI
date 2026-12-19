"""T6 语义审查请求/响应模型（阶段 D 第 7 项 Verifier）。

口径：

- 语义审查**必须**看到生成正文与被引用的 Claim 原文才能判断“是否改写/夸大”，
  因此请求携带这两类文本；**不携带**证据定位、身份信息、简历原文或未引用的事实。
- 响应只有结构化审查结论（状态 + 问题列表 + 说明），**不产出正文、不改写内容**。
- `extra="forbid"`：契约漂移（偷偷夹带新的自由文本/指令字段）立刻 422。
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

from app.schemas.credential import AiCredential
from app.schemas.generation import MaterialKind


def _camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(word.capitalize() for word in rest)


class _CamelModel(BaseModel):
    model_config = ConfigDict(
        alias_generator=_camel, populate_by_name=True, extra="forbid"
    )


class SemanticFact(_CamelModel):
    """被生成内容引用的单条事实（只含版本级 ID 与原文，不含定位/身份）。"""

    claim_id: str = Field(min_length=1, max_length=128)
    claim_text: str = Field(min_length=1, max_length=4000)


class SemanticReviewRequest(_CamelModel):
    """语义审查请求。"""

    kind: MaterialKind
    content: str = Field(min_length=1, max_length=200_000, description="待审查的材料正文")
    facts: list[SemanticFact] = Field(
        min_length=1, max_length=200, description="正文引用的事实原文（至少一条）"
    )
    #: BYOK 用户凭据（E.24-A）；缺省时回落环境（平台）配置，行为与旧版本一致。
    credential: AiCredential | None = None


class SemanticIssue(_CamelModel):
    """单条语义问题。"""

    location: str = Field(min_length=1, max_length=200)
    problem: str = Field(min_length=1, max_length=500)
    severity: Literal["must_fix", "minor"]
    fix: str = Field(min_length=1, max_length=500)


class SemanticReviewResponse(_CamelModel):
    """语义审查结论（不含任何正文回写）。"""

    reviewer_id: str = Field(min_length=1, max_length=128)
    model_status: str = Field(min_length=1, max_length=64)
    mode: Literal["LLM"]
    status: Literal["CLEAN", "MINOR_ISSUES", "MUST_FIX", "UNCERTAIN"]
    issues: list[SemanticIssue] = Field(default_factory=list, max_length=50)
    note: str = Field(min_length=1, max_length=1000)
