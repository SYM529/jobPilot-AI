"""结构化材料选择服务（E.6-B1-c）。

**能力声明（必须如实理解）**：本服务当前**没有真实模型**——`MODEL_STATUS` 为
`NOT_CONFIGURED`，默认 provider 不存在时一律抛 {@link ModelNotConfigured}，
路由层映射为 503 + 业务码 `9003`（NOT_CONFIGURED），**绝不返回空 Claim 列表冒充
生成成功**，也不静默降级为本地模板（模板生成在 Spring 侧，与这里无关）。

请求/响应不涉及任何个人事实文本：入参只有材料类型与 Claim 元数据
（claimId + category），出参只有 Claim ID 有序集合——即使未来接入真实模型，
"模型不产出正文"这一约束由本服务的返回类型结构性保证。

**输出校验（不信任 provider）**：即使提供了 provider（当前仅测试注入），
其返回仍被强制校验：非空、无重复、每个 Claim ID ∈ 入参槽位集合、
元素为非空字符串、数量不超过入参——任一不满足即 {@link InvalidSelection}，
路由层映射为 502 + 业务码 9004。Spring 侧仍会再做一次准入校验
（本服务无权决定哪些事实可以进入材料）。
"""

from __future__ import annotations

from typing import Callable, Sequence

#: 生成器标识（写入 Spring 版本 generator 字段：generation:<id>）。
GENERATOR_ID = "ai-service-structured-v1"

#: 真实模型状态：未配置（本阶段唯一真实状态）。
MODEL_STATUS_NOT_CONFIGURED = "NOT_CONFIGURED"

#: 真实模型状态：已配置（仅当 provider 被真实接入时使用；当前不可达）。
MODEL_STATUS_CONFIGURED = "CONFIGURED"


class ModelNotConfigured(Exception):
    """真实模型 / provider 未配置：必须显式失败，不得伪装成功。"""


class InvalidSelection(Exception):
    """provider 输出不满足契约（未知 Claim ID、重复、空列表、非字符串等）。"""


#: provider 签名：材料类型 + 准入 Claim ID 有序列表 → 选择后的 Claim ID 有序列表。
SelectionProvider = Callable[[str, Sequence[str]], Sequence[str]]

_provider: SelectionProvider | None = None


def set_provider_for_tests(provider: SelectionProvider | None) -> None:
    """注入 provider（**仅供测试**；生产路径无配置来源，恒为 None）。"""
    global _provider
    _provider = provider


def reset_for_tests() -> None:
    """清除 provider（仅供测试）。"""
    global _provider
    _provider = None


def is_configured() -> bool:
    """真实模型是否已配置（当前恒为 False）。"""
    return _provider is not None


def model_status() -> str:
    """如实状态字符串。"""
    return MODEL_STATUS_CONFIGURED if _provider is not None else MODEL_STATUS_NOT_CONFIGURED


def select(kind: str, claim_ids: Sequence[str]) -> list[str]:
    """选择参与材料的事实槽位（只返回 Claim ID，不返回任何文本）。

    :raises ModelNotConfigured: 没有已配置的 provider（当前生产唯一状态）
    :raises InvalidSelection: provider 输出违反契约（fail-closed）
    """
    provider = _provider
    if provider is None:
        raise ModelNotConfigured(
            "结构化材料生成模型未配置（NOT_CONFIGURED）；"
            "请使用本地模板生成（local-template-v1）或完成模型授权接入后重试"
        )

    ordered = provider(kind, list(claim_ids))

    # ---- 独立校验：不信任 provider 输出 ----
    if not isinstance(ordered, (list, tuple)) or len(ordered) == 0:
        raise InvalidSelection("provider 输出为空或类型非法")
    if len(ordered) > len(claim_ids):
        raise InvalidSelection("provider 输出条数超过入参槽位数")
    allowed = set(claim_ids)
    seen: set[str] = set()
    for item in ordered:
        if not isinstance(item, str) or not item.strip():
            raise InvalidSelection("provider 输出包含非字符串或空 Claim 标识")
        if item not in allowed:
            raise InvalidSelection("provider 输出包含未知 Claim 标识")
        if item in seen:
            raise InvalidSelection("provider 输出包含重复 Claim 标识")
        seen.add(item)
    return list(ordered)
