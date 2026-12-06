"""服务元信息路由（E.2-A3）。

只声明"有哪些能力、是否已实现"，不提供任何业务调用入口。
真正的业务路由在对应阶段实现后逐个挂载；不预先创建返回空壳的端点。
"""

from __future__ import annotations

from fastapi import APIRouter

from app.core.config import settings
from app.schemas.capabilities import CapabilitiesResponse, CapabilityItem

router = APIRouter(tags=["meta"])

#: 计划能力清单。`implemented` 必须反映**当前事实**，实现后同步修改此处与对应测试。
_PLANNED_CAPABILITIES: tuple[CapabilityItem, ...] = (
    CapabilityItem(
        name="document_text_extraction",
        implemented=True,
        note="E.3-A/E.3-A1：DOCX 与 PDF 文本提取已实现（PDF 由 pypdf 提取，无 OCR）",
    ),
    CapabilityItem(
        name="job_requirement_extraction",
        implemented=True,
        note="E.4-A：职位要求结构化提取（确定性规则，非大模型）；需内部 HMAC 签名",
    ),
    CapabilityItem(
        name="resume_fact_extraction",
        implemented=True,
        note=(
            "E.5-C：简历候选事实抽取（确定性规则基线，非大模型）；"
            "真实模型 NOT_CONFIGURED——未获模型服务商与数据出境授权前不调用外部模型"
        ),
    ),
    CapabilityItem(
        name="resume_fact_llm_extraction",
        implemented=False,
        note="简历事实大模型语义抽取；NOT_CONFIGURED：待外部模型授权后按同一契约接入",
    ),
    CapabilityItem(
        name="resume_parsing",
        implemented=False,
        note="简历结构化语义解析（姓名/教育/经历等）；依赖 Claim 体系，属后续阶段",
    ),
    CapabilityItem(
        name="claim_verification",
        implemented=False,
        note="事实条目核验；依赖事实库与人工校对流程",
    ),
    CapabilityItem(
        name="job_matching",
        implemented=False,
        note="匹配打分在 Spring Boot 侧（确定性规则）；AI 服务只负责要求提取，不参与打分",
    ),
    CapabilityItem(
        name="content_generation",
        implemented=False,
        note="生成能力；需先具备可核验的事实基础，且对外动作须经审批",
    ),
    CapabilityItem(
        name="structured_material_generation",
        implemented=False,
        note=(
            "E.6-B1-c：结构化材料事实选择端点已就绪（POST /api/v1/generation/materials，"
            "内部 HMAC）；真实模型 NOT_CONFIGURED——返回 503/9003，"
            "不返回正文、不伪装成功。本地模板生成在 Spring 侧（local-template-v1）"
        ),
    ),
    CapabilityItem(
        name="semantic_verification",
        implemented=False,
        note=(
            "T6 语义审查端点已就绪（POST /api/v1/verification/semantic，内部 HMAC）；"
            "真实模型 NOT_CONFIGURED——返回 503/9003，不返回 CLEAN 冒充通过。"
            "结构替代审查在 Spring 侧（STRUCTURAL_ONLY）"
        ),
    ),
    CapabilityItem(
        name="internal_authentication",
        implemented=True,
        note="E.4-A：内部 HMAC-SHA256 鉴权（验签→时间窗→nonce）；未配置密钥时一律拒绝",
    ),
)


@router.get(
    "/capabilities",
    response_model=CapabilitiesResponse,
    summary="能力清单",
    description="列出计划中的能力及其实施状态；本阶段全部为未实现。",
)
def capabilities() -> CapabilitiesResponse:
    return CapabilitiesResponse(
        api_version=settings.api_prefix, items=list(_PLANNED_CAPABILITIES)
    )
