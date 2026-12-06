"""T6 语义审查服务（阶段 D 第 7 项 Verifier）。

**能力声明（必须如实理解）**：本服务当前**没有真实模型**——默认返回
`NOT_CONFIGURED`，生产 provider 恒为 None，路由层映射为 503 + 业务码 `9003`。
本阶段只完成契约、结构与校验；真实 LLM 需在外部模型授权后按同一 provider
接口接入，**不得**用一个假实现冒充语义审查。

**边界**：

- 输入是生成正文 + 被引用事实原文；输出只有审查结论与问题列表，
  不存在“模型返回改写后正文”的通道；
- provider 输出**不被信任**：状态枚举、问题必填项、severity、长度、状态与
  问题的一致性全部独立校验，违约即 `InvalidReview`（路由层 502/9005）；
- 日志只记录材料类型、正文长度、事实条数，不记录任何正文/事实文本。
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Callable, Sequence

#: 审查器标识（Spring 侧记录用）。
REVIEWER_ID = "ai-service-semantic-v1"

MODEL_STATUS_NOT_CONFIGURED = "NOT_CONFIGURED"
MODEL_STATUS_CONFIGURED = "CONFIGURED"

#: 允许的审查结论（与 Spring `VerificationReport.SemanticReviewStatus` 对齐）。
_ALLOWED_STATUSES = frozenset({"CLEAN", "MINOR_ISSUES", "MUST_FIX", "UNCERTAIN"})

#: 允许的问题严重度。
_ALLOWED_SEVERITIES = frozenset({"must_fix", "minor"})

_MAX_ISSUES = 50
_MAX_NOTE = 1000


class ModelNotConfigured(Exception):
    """真实语义审查模型未配置：必须显式失败，不得伪装成“无需人工审核”。"""


class InvalidReview(Exception):
    """provider 输出不满足契约（状态非法、问题缺失、字段超长等）。"""


@dataclass(frozen=True)
class SemanticIssue:
    location: str
    problem: str
    severity: str
    fix: str


@dataclass(frozen=True)
class SemanticResult:
    status: str
    issues: tuple[SemanticIssue, ...]
    note: str


#: provider 签名：材料类型 + 正文 + [(claimId, claimText)] → 审查结论。
ReviewProvider = Callable[[str, str, Sequence[tuple[str, str]]], SemanticResult]

_provider: ReviewProvider | None = None


def set_provider_for_tests(provider: ReviewProvider | None) -> None:
    """注入 provider（**仅供测试**；生产路径无配置来源，恒为 None）。"""
    global _provider
    _provider = provider


def reset_for_tests() -> None:
    """清除 provider（仅供测试）。"""
    global _provider
    _provider = None


def is_configured() -> bool:
    return _provider is not None


def model_status() -> str:
    return MODEL_STATUS_CONFIGURED if _provider is not None else MODEL_STATUS_NOT_CONFIGURED


def review(kind: str, content: str, facts: Sequence[tuple[str, str]]) -> SemanticResult:
    """审查生成正文与引用事实的一致性。

    :raises ModelNotConfigured: 没有已配置的 provider（当前生产唯一状态）
    :raises InvalidReview: provider 输出违反契约（fail-closed）
    """
    provider = _provider
    if provider is None:
        raise ModelNotConfigured(
            "语义审查模型未配置（NOT_CONFIGURED）；"
            "未获模型授权前不调用外部模型，本次不进行自动语义放行"
        )

    result = provider(kind, content, list(facts))
    _validate(result)
    return result


def _validate(result: SemanticResult) -> None:
    if not isinstance(result, SemanticResult):
        raise InvalidReview("provider 输出类型非法")
    if result.status not in _ALLOWED_STATUSES:
        raise InvalidReview("provider 输出状态非法")
    if not isinstance(result.note, str) or not result.note.strip():
        raise InvalidReview("provider 输出缺少说明")
    if len(result.note) > _MAX_NOTE:
        raise InvalidReview("provider 说明超长")
    if not isinstance(result.issues, tuple):
        raise InvalidReview("provider 问题列表类型非法")
    if len(result.issues) > _MAX_ISSUES:
        raise InvalidReview("provider 问题条数超限")

    for issue in result.issues:
        if not isinstance(issue, SemanticIssue):
            raise InvalidReview("provider 问题条目类型非法")
        for value, name, limit in (
            (issue.location, "location", 200),
            (issue.problem, "problem", 500),
            (issue.fix, "fix", 500),
        ):
            if not isinstance(value, str) or not value.strip():
                raise InvalidReview(f"provider 问题条目缺少 {name}")
            if len(value) > limit:
                raise InvalidReview(f"provider 问题条目 {name} 超长")
        if issue.severity not in _ALLOWED_SEVERITIES:
            raise InvalidReview("provider 问题严重度非法")

    if result.status in ("MUST_FIX", "MINOR_ISSUES") and not result.issues:
        raise InvalidReview("provider 判定存在问题但未给出问题明细")
    if result.status == "CLEAN" and result.issues:
        raise InvalidReview("provider 判定无问题却返回了问题明细")
