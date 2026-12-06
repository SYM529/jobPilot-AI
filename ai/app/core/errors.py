"""统一错误处理（E.2-A3）。

目标：让 AI 服务的错误响应形状**稳定**，调用方（Spring Boot）不需要针对
不同端点写不同解析逻辑。

三条约束：
1. 不返回堆栈、内部类名或第三方库的原始错误对象；
2. 业务码与 HTTP 状态码分开表达（业务码非 0，且不直接等于 HTTP 状态）；
3. "未实现"必须显式拒绝（501），不得返回 200 的空壳。
"""

from __future__ import annotations

from typing import Any

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.core.trust import InternalCallerNotVerified
from app.schemas.common import FieldViolation

# ---------------------------------------------------------------------------
# 错误码（与后端 ApiResponse 的错误码**语义**对齐，但各自独立维护）
# ---------------------------------------------------------------------------

CODE_INVALID_ARGUMENT = 1001
CODE_NOT_FOUND = 1005
CODE_METHOD_NOT_ALLOWED = 1006
CODE_INTERNAL_ERROR = 5000
CODE_NOT_IMPLEMENTED = 9001
CODE_UNAUTHORIZED_CALLER = 9002

#: HTTP 状态 → 业务码的显式映射；未列出的状态统一落到 5000。
_STATUS_TO_CODE: dict[int, int] = {
    404: CODE_NOT_FOUND,
    405: CODE_METHOD_NOT_ALLOWED,
    422: CODE_INVALID_ARGUMENT,
}


class FeatureNotImplemented(Exception):
    """能力尚未实现。

    用异常而非"返回空结果"来表达，是为了避免调用方把空壳当成成功。
    """

    def __init__(self, feature: str, message: str | None = None) -> None:
        self.feature = feature
        self.message = message or f"能力尚未实现：{feature}"
        super().__init__(self.message)


class HttpError(Exception):
    """带 HTTP 状态与业务码的显式错误（E.4-A）。

    用于**已经完成鉴权之后**的业务校验失败：需要自定义业务码与字段明细，
    又不想依赖框架的 4xx 默认形状。
    """

    def __init__(
        self,
        status_code: int,
        code: int,
        message: str,
        details: list[dict[str, str]] | None = None,
    ) -> None:
        self.status_code = status_code
        self.code = code
        self.message = message
        self.details = details or []
        super().__init__(message)


def _error_body(code: int, message: str, details: list[FieldViolation] | None = None) -> dict[str, Any]:
    return {
        "code": code,
        "message": message,
        "details": [item.model_dump() for item in (details or [])],
    }


def _field_path(loc: tuple[Any, ...]) -> str:
    """把 pydantic 的 loc 元组转成 ".field" 形式的可读路径（去掉 body/query 前缀）。"""
    parts = [str(item) for item in loc if item not in ("body", "query", "path", "header")]
    return ".".join(parts) if parts else "(request)"


def install_error_handlers(app: FastAPI) -> None:
    """注册全局异常处理器。必须在 include_router 之前或之后均可，幂等。"""

    @app.exception_handler(RequestValidationError)
    async def _handle_validation(
        _request: Request, exc: RequestValidationError
    ) -> JSONResponse:
        details = [
            FieldViolation(
                field=_field_path(tuple(error.get("loc", ()))),
                reason=str(error.get("msg", "取值不合法")),
            )
            for error in exc.errors()
        ]
        return JSONResponse(
            status_code=422,
            content=_error_body(CODE_INVALID_ARGUMENT, "请求参数校验失败", details),
        )

    @app.exception_handler(FeatureNotImplemented)
    async def _handle_not_implemented(
        _request: Request, exc: FeatureNotImplemented
    ) -> JSONResponse:
        return JSONResponse(
            status_code=501,
            content=_error_body(CODE_NOT_IMPLEMENTED, exc.message),
        )

    @app.exception_handler(HttpError)
    async def _handle_http_error(_request: Request, exc: HttpError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content={
                "code": exc.code,
                "message": exc.message,
                "details": exc.details,
            },
        )

    @app.exception_handler(InternalCallerNotVerified)
    async def _handle_unverified_caller(
        _request: Request, exc: InternalCallerNotVerified
    ) -> JSONResponse:
        # 503：调用方身份无法验证时**拒绝服务**，而不是降级放行。
        # 消息只说明原因类别，不回显密钥、签名或头部原文。
        return JSONResponse(
            status_code=503,
            content=_error_body(CODE_UNAUTHORIZED_CALLER, str(exc)),
        )

    @app.exception_handler(StarletteHTTPException)
    async def _handle_http(_request: Request, exc: StarletteHTTPException) -> JSONResponse:
        code = _STATUS_TO_CODE.get(exc.status_code, CODE_INTERNAL_ERROR)
        message = exc.detail if isinstance(exc.detail, str) else "请求失败"
        return JSONResponse(status_code=exc.status_code, content=_error_body(code, message))

    @app.exception_handler(Exception)
    async def _handle_unexpected(_request: Request, _exc: Exception) -> JSONResponse:
        # 故意不回传异常内容：内部实现细节只应出现在服务端日志里
        return JSONResponse(
            status_code=500,
            content=_error_body(CODE_INTERNAL_ERROR, "服务内部错误"),
        )
