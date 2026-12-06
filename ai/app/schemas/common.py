"""通用响应与错误模型（E.2-A3）。"""

from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field


class FieldViolation(BaseModel):
    """字段级校验失败明细。

    只承载"哪个字段、为什么"，不带异常类型与堆栈。
    """

    model_config = ConfigDict(extra="forbid")

    field: str = Field(description="字段路径，如 name 或 items[0].url")
    reason: str = Field(description="面向调用方的原因描述")


class ErrorResponse(BaseModel):
    """AI 服务统一错误结构。

    字段语义与后端 `ApiResponse` 的错误分支对齐（code / message / details），
    但**不是**同一份契约：AI 服务只面向内部调用方，不对外暴露。
    """

    model_config = ConfigDict(extra="forbid")

    code: int = Field(description="错误码；0 保留给成功，错误一律非 0")
    message: str = Field(description="面向调用方的简短说明")
    details: list[FieldViolation] = Field(
        default_factory=list, description="字段级明细；无明细时为空数组"
    )
