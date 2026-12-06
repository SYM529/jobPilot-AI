"""简历事实抽取请求/响应模型（E.5-C）。

字段统一使用 snake_case 定义、camelCase 序列化（与 Spring 侧 Jackson 默认命名一致），
`extra="forbid"` 保证契约漂移立刻暴露——未知字段直接 422，不静默忽略。

**能力边界（必须如实理解）**：

- 本组模型服务的是*简历事实候选抽取*：输入已解析的简历纯文本，
  输出候选事实（类别 + 事实文本 + 原文证据 + 字符偏移 + 段落定位）。
- 当前实现是**确定性规则抽取器**（`app.services.resume_fact_extractor`），
  **不是大模型语义理解**；真实模型能力为 `NOT_CONFIGURED`——在获得
  外部模型服务商与数据出境授权之前，本服务不调用任何外部模型，
  也不发送任何简历正文到未批准的外部服务。
- 所有候选都携带 `start_offset`/`end_offset`，**指向输入原文的逐字片段**；
  调用方（Spring）会再次做逐字校验，本服务不承诺"校验豁免"。
- `page` 恒为 `null`：解析得到的纯文本没有页边界信息，规则抽取器
  **不编造页码**（locator 契约允许 page=null，char 区间才是逐字校验的依据）。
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


FactCategory = Literal[
    "skill", "experience", "education", "project", "achievement", "certification"
]


class ExtractResumeFactsRequest(_CamelModel):
    """简历事实抽取请求（正文已在 Spring 侧解析并验证）。"""

    resume_text: str = Field(min_length=1, max_length=200_000, description="简历纯文本全文")


class ResumeFactItem(_CamelModel):
    """单条候选事实。

    `evidence_text` 与 `start_offset`/`end_offset` 必须指向输入原文的逐字片段；
    `fact_text` 在规则抽取器下与证据一致（不生成原文没有的内容）。
    """

    category: FactCategory
    fact_text: str = Field(min_length=1, max_length=2000)
    evidence_text: str = Field(min_length=1, max_length=2000)
    start_offset: int = Field(ge=0)
    end_offset: int = Field(gt=0)
    # E.9-R1：段落序号 1-based（第一段 = 1）；E.9-R2：允许 null（= 无法确定段落），键恒存在
    paragraph: int | None = Field(default=None, ge=1)
    page: int | None = None


class ExtractResumeFactsResponse(_CamelModel):
    """简历事实抽取响应。

    `model_status` 明确声明真实模型接入状态：当前恒为 `NOT_CONFIGURED`。
    `unlocatable` 为预留通道：规则抽取器产生的候选必然可定位（恒为空）；
    未来真实模型输出无法可靠定位时，条目落入此列表并**不得**作为候选下发。
    """

    extractor_version: str
    model_status: Literal["NOT_CONFIGURED"]
    real_model: bool = False
    candidates: list[ResumeFactItem] = Field(default_factory=list)
    unlocatable: list[dict] = Field(default_factory=list)
