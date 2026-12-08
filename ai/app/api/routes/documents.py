"""文档解析路由（E.3-A；E.3-A1 按 U-1 补 PDF）。

架构归属：`phase-d-system-architecture.md` 明确「FastAPI | 文档解析…」，
Spring 只负责存储与编排，解析在此实现。

能力（U-1 正式裁决后）：
- DOCX：正文段落 + 表格文本提取（标准库实现）；
- TXT：严格 UTF-8 纯文本（允许 BOM）；
- PDF：pypdf 逐页提取（多页/加密/损坏/扫描件均有明确失败原因）。

**传输协议说明**：FastAPI 的 multipart 表单解析依赖 `python-multipart`，
本项目 requirements 未包含——因此内部接口采用「原始字节 body + `fileType` 查询参数」
的最小协议（`application/octet-stream`），不引入额外依赖。这是内部服务间契约，不对外暴露。

本路由只做文本提取，不做语义字段识别，也不做任何外部网络访问或 LLM 调用。

**鉴权**：与事实抽取等其他内部接口一致，要求内部 HMAC 签名
（``app.core.internal_auth``）。未配置密钥时一律拒绝（fail-closed），
不会出现"无签名也能解析"的旁路。
"""

from __future__ import annotations

from fastapi import APIRouter, HTTPException, Query, Request

from app.core.internal_auth import verify_and_consume
from app.schemas.documents import ExtractResponse
from app.services import document_extractor
from app.services.document_extractor import DocumentExtractionError

router = APIRouter(tags=["documents"])


@router.post(
    "/documents/extract",
    response_model=ExtractResponse,
    summary="提取简历文本（PDF / DOCX / TXT）",
    description=(
        "请求体为文件原始字节（application/octet-stream），类型由 fileType 指定（pdf|docx|txt）。"
        "返回可读取的纯文本或显式失败原因；不做 OCR、不做外部调用。"
    ),
)
async def extract_document(
    request: Request,
    file_type: str = Query(alias="fileType", pattern="^(pdf|docx|txt)$"),
) -> ExtractResponse:
    declared_length = request.headers.get("content-length")
    if declared_length is not None:
        try:
            length = int(declared_length)
        except ValueError:
            raise HTTPException(status_code=422, detail="invalid_content_length") from None
        if length > document_extractor.MAX_FILE_BYTES:
            # 先把请求体读完丢弃，再回 422：否则连接被中途关闭，客户端只能看到连接中断
            async for _chunk in request.stream():
                pass
            raise HTTPException(status_code=422, detail="file_too_large")

    content = await request.body()
    if len(content) > document_extractor.MAX_FILE_BYTES:
        raise HTTPException(status_code=422, detail="file_too_large")

    # 内部调用鉴权：签名覆盖请求体，必须在解析前完成（失败一律 503，不降级放行）
    verify_and_consume(request.headers, request.method, request.url.path, content)

    try:
        text = document_extractor.extract(content, file_type)
    except DocumentExtractionError as error:
        if error.reason in ("content_type_mismatch", "file_too_large"):
            # 请求本身不合法（伪装/超限）：422，调用方据此走 400/415 语义
            raise HTTPException(status_code=422, detail=error.reason) from None
        # 空文本 / 扫描件 / 损坏 / 加密：200 + status=failed（显式失败，Spring 记为 failed）
        return ExtractResponse(status="failed", reason=error.reason)

    return ExtractResponse(status="succeeded", text=text)
