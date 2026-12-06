"""简历文本提取（E.3-A；E.3-A1 按 U-1 正式裁决补 PDF；MVP 补 TXT）。

能力边界（诚实声明）：
- **DOCX**：标准库 `zipfile` + `xml.etree.ElementTree` 解析 OOXML，提取正文段落与表格文本，
  段落之间以换行分隔、表格行内单元格以 ` | ` 分隔。**不依赖任何第三方库**。
- **TXT**：严格 UTF-8 解码（允许 BOM），统一换行；不做编码猜测，非 UTF-8 显式失败。
- **PDF**：使用 `pypdf`（BSD-3-Clause，仅此一个新增依赖）逐页提取文本；
  多页以空行分隔；加密且无空密码可解 → `encrypted_pdf`；损坏 → `damaged_file`；
  纯图片扫描件没有可提取文本 → `empty_text`（**不宣称 OCR**）。

所有失败都通过 `DocumentExtractionError(reason)` 上抛，调用方据此返回显式失败，
不产生"空成功"；PDF 原始字节与正文**不写日志**。
"""

from __future__ import annotations

import io
import logging
import re
import zipfile
import xml.etree.ElementTree as ET

from pypdf import PdfReader

#: pypdf 对损坏文件会打 "EOF marker not found" 之类告警——语义已由我们统一为
#: damaged_file 返回，日志只保留错误级别，避免噪声与潜在的文档结构信息外泄。
logging.getLogger("pypdf").setLevel(logging.ERROR)

#: 支持的文件类型（与 Spring 侧 ResumeFileType 对齐）
SUPPORTED_TYPES = ("pdf", "docx", "txt")

_W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"

#: 单个文件最大字节数（U-5 正式裁决：10 MiB，与 Spring 端一致；双端双重校验）
MAX_FILE_BYTES = 10 * 1024 * 1024

#: PDF 最大页数（防解压炸弹/异常大文档；超出即显式失败，不静默截断）
MAX_PDF_PAGES = 500

#: 允许出现在 DOCX 条目名里的最大长度（防异常 zip 条目）
_MAX_ENTRY_NAME = 256


class DocumentExtractionError(Exception):
    """提取失败（携带机器可读原因码，不含文档正文）。"""

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


def detect_type(filename: str | None) -> str:
    """由扩展名判定类型。"""
    if not filename:
        raise DocumentExtractionError("missing_filename")
    lower = filename.lower()
    if lower.endswith(".pdf"):
        return "pdf"
    if lower.endswith(".docx"):
        return "docx"
    if lower.endswith(".txt"):
        return "txt"
    raise DocumentExtractionError("unsupported_file_type")


def extract(content: bytes, file_type: str) -> str:
    """提取文本；空文本/损坏/不支持都抛 DocumentExtractionError。"""
    if not content:
        raise DocumentExtractionError("empty_file")
    if len(content) > MAX_FILE_BYTES:
        raise DocumentExtractionError("file_too_large")

    if file_type == "pdf":
        return extract_pdf(content)
    if file_type == "docx":
        return extract_docx(content)
    if file_type == "txt":
        return extract_txt(content)
    raise DocumentExtractionError("unsupported_file_type")


def extract_txt(content: bytes) -> str:
    """TXT 文本提取：严格 UTF-8（允许 BOM），统一换行，不做编码猜测。"""
    try:
        text = content.decode("utf-8-sig")
    except UnicodeDecodeError:
        raise DocumentExtractionError("content_type_mismatch") from None
    if "\x00" in text:
        raise DocumentExtractionError("content_type_mismatch")
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    if not text:
        raise DocumentExtractionError("empty_text")
    return text


def extract_pdf(content: bytes) -> str:
    """PDF 文本提取（U-1：pypdf）。

    - 多页：逐页提取，页间以空行分隔（`\\n\\n`）；
    - 加密：先尝试空密码（部分 PDF 仅限制编辑权限）；仍不可解 → `encrypted_pdf`；
    - 损坏/伪造：`damaged_file` / `content_type_mismatch`；
    - 无可提取文本（含纯图片扫描件）→ `empty_text`，**不宣称 OCR**；
    - 页数超限 → `too_many_pages`。
    """
    if not content.startswith(b"%PDF-"):
        raise DocumentExtractionError("content_type_mismatch")

    try:
        reader = PdfReader(io.BytesIO(content), strict=False)
    except Exception:  # pypdf 对损坏文件抛多种异常，统一为"损坏"
        raise DocumentExtractionError("damaged_file") from None

    if reader.is_encrypted:
        try:
            if not reader.decrypt(""):
                raise DocumentExtractionError("encrypted_pdf")
        except DocumentExtractionError:
            raise
        except Exception:
            raise DocumentExtractionError("encrypted_pdf") from None

    try:
        page_count = len(reader.pages)
    except Exception:
        raise DocumentExtractionError("damaged_file") from None
    if page_count == 0:
        raise DocumentExtractionError("empty_text")
    if page_count > MAX_PDF_PAGES:
        raise DocumentExtractionError("too_many_pages")

    page_texts: list[str] = []
    for index in range(page_count):
        try:
            page_text = reader.pages[index].extract_text() or ""
        except Exception:
            # 单页提取失败不掩盖整份文档：该页视为无文本（其他页仍可用）
            page_text = ""
        cleaned = page_text.strip()
        if cleaned:
            page_texts.append(cleaned)

    text = "\n\n".join(page_texts)
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    if not text:
        # 纯图片扫描件走这里：明确"无可提取文本"，绝不谎报已 OCR
        raise DocumentExtractionError("empty_text")
    return text


def extract_docx(content: bytes) -> str:
    """DOCX 正文（段落 + 表格）→ 纯文本。"""
    if not content.startswith(b"PK\x03\x04"):
        raise DocumentExtractionError("content_type_mismatch")
    try:
        with zipfile.ZipFile(io.BytesIO(content)) as archive:
            names = archive.namelist()
            if len(names) > 2048 or any(len(name) > _MAX_ENTRY_NAME for name in names):
                raise DocumentExtractionError("damaged_file")
            if "word/document.xml" not in names:
                raise DocumentExtractionError("damaged_file")
            with archive.open("word/document.xml") as document:
                xml_bytes = document.read()
    except DocumentExtractionError:
        raise
    except (zipfile.BadZipFile, OSError, KeyError, RuntimeError):
        # 损坏/加密（无法作为 zip 读取）/条目异常：统一"损坏文件"
        raise DocumentExtractionError("damaged_file") from None

    try:
        root = ET.fromstring(xml_bytes)
    except ET.ParseError:
        raise DocumentExtractionError("damaged_file") from None

    body = root.find(f"{_W}body")
    if body is None:
        raise DocumentExtractionError("damaged_file")

    blocks: list[str] = []
    for child in list(body):
        if child.tag == f"{_W}p":
            text = _paragraph_text(child)
            if text:
                blocks.append(text)
        elif child.tag == f"{_W}tbl":
            blocks.append(_table_text(child))
    text = "\n".join(block for block in blocks if block.strip())
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    if not text:
        raise DocumentExtractionError("empty_text")
    return text


def _paragraph_text(paragraph: ET.Element) -> str:
    """段落内所有 w:t 文本；w:tab → 制表符；w:br/w:cr → 换行。"""
    parts: list[str] = []
    for node in paragraph.iter():
        if node.tag == f"{_W}t":
            parts.append(node.text or "")
        elif node.tag == f"{_W}tab":
            parts.append("\t")
        elif node.tag in (f"{_W}br", f"{_W}cr"):
            parts.append("\n")
    return "".join(parts).strip()


def _table_text(table: ET.Element) -> str:
    """表格：行内单元格以 ` | ` 连接，行以换行分隔（保留结构化阅读顺序）。"""
    rows: list[str] = []
    for row in table.findall(f"{_W}tr"):
        cells: list[str] = []
        for cell in row.findall(f"{_W}tc"):
            cell_paragraphs = [
                _paragraph_text(p) for p in cell.findall(f"{_W}p")
            ]
            cell_text = " ".join(p for p in cell_paragraphs if p).strip()
            cells.append(cell_text)
        if any(cells):
            rows.append(" | ".join(cells).strip())
    return "\n".join(rows)
