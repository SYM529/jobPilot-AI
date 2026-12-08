"""简历文档解析测试（E.3-A；E.3-A1 补 PDF）。

三个层次：
1. **单元**：直接调用 `document_extractor`——DOCX（段落/表格/空/损坏/伪装）与
   PDF（单页/多页/空/扫描件/损坏/加密/伪装/超限）；不依赖网络。
2. **HTTP**：起临时 uvicorn（项目未安装 httpx），urllib 发原始字节请求。
3. **边界**：10 MiB 上限（U-5）在解析层同样生效。

说明：**中文 PDF 用例 NOT_RUN**——生成内嵌 CJK 字体的 PDF 需要额外字体/库（本阶段
禁止扩大依赖），因此不下结论；pypdf 对带 ToUnicode 映射的中文 PDF 具备提取能力，
真机样例验证留待有真实中文 PDF 时进行（已登记在未实现边界报告）。
"""

from __future__ import annotations

import io
import json
import socket
import threading
import time
import unittest
import urllib.error
import urllib.request
import uuid
import zipfile

import uvicorn
from pydantic import SecretStr
from pypdf import PdfReader, PdfWriter

from app.core import internal_auth
from app.core.config import settings
from app.core.internal_auth import (
    HEADER_NONCE,
    HEADER_SIGNATURE,
    HEADER_TIMESTAMP,
    HEADER_USER_ID,
    sign,
)
from app.main import app
from app.services import document_extractor
from app.services.document_extractor import DocumentExtractionError

_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))

TEST_SECRET = "e3a-test-secret-not-a-production-key"
PATH = "/api/v1/documents/extract"


# ---------------------------------------------------------------------------
# 测试夹具：最小 DOCX 与最小 PDF（均为内存构造，不依赖外部文件/字体）
# ---------------------------------------------------------------------------


def _minimal_docx(*, paragraphs: list[str], table_rows: list[list[str]] | None = None) -> bytes:
    ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    para_xml = "".join(
        f"<w:p><w:r><w:t xml:space=\"preserve\">{text}</w:t></w:r></w:p>" for text in paragraphs
    )
    table_xml = ""
    if table_rows:
        rows = "".join(
            "<w:tr>" + "".join(
                f"<w:tc><w:p><w:r><w:t>{cell}</w:t></w:r></w:p></w:tc>" for cell in row
            ) + "</w:tr>"
            for row in table_rows
        )
        table_xml = f"<w:tbl>{rows}</w:tbl>"
    document = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        f"<w:document xmlns:w=\"{ns}\"><w:body>{para_xml}{table_xml}</w:body></w:document>"
    )
    content_types = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
        "</Types>"
    )
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("[Content_Types].xml", content_types)
        archive.writestr("word/document.xml", document)
    return buffer.getvalue()


def _build_pdf(page_texts: list[str]) -> bytes:
    """生成合法的最小 PDF（单字体、无压缩内容流、正确 xref），用于解析测试。"""
    objects: list[bytes] = []

    def add(body: bytes) -> int:
        objects.append(body)
        return len(objects)

    font_id = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    catalog_id = add(b"")  # 占位，稍后回填
    pages_id = add(b"")
    page_ids: list[int] = []
    for text in page_texts:
        escaped = text.replace("\\", r"\\").replace("(", r"\(").replace(")", r"\)")
        stream = f"BT /F1 12 Tf 20 100 Td ({escaped}) Tj ET".encode("latin-1")
        content_id = add(
            b"<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream"
        )
        page_ids.append(add(
            b"<< /Type /Page /Parent " + str(pages_id).encode() + b" 0 R "
            b"/MediaBox [0 0 300 144] /Resources << /Font << /F1 "
            + str(font_id).encode() + b" 0 R >> >> /Contents "
            + str(content_id).encode() + b" 0 R >>"
        ))
    kids = " ".join(f"{pid} 0 R" for pid in page_ids)
    objects[pages_id - 1] = f"<< /Type /Pages /Kids [{kids}] /Count {len(page_ids)} >>".encode()
    objects[catalog_id - 1] = f"<< /Type /Catalog /Pages {pages_id} 0 R >>".encode()

    out = bytearray(b"%PDF-1.4\n")
    offsets: list[int] = []
    for index, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{index} 0 obj\n".encode() + body + b"\nendobj\n"
    xref_pos = len(out)
    size = len(objects) + 1
    out += f"xref\n0 {size}\n".encode() + b"0000000000 65535 f \n"
    for offset in offsets:
        out += f"{offset:010d} 00000 n \n".encode()
    out += (
        f"trailer\n<< /Size {size} /Root {catalog_id} 0 R >>\n"
        f"startxref\n{xref_pos}\n%%EOF\n"
    ).encode()
    return bytes(out)


def _encrypted_pdf() -> bytes:
    """用 pypdf 生成有密码的 PDF（默认 RC4-128，无需 cryptography extra）。"""
    reader = PdfReader(io.BytesIO(_build_pdf(["secret content"])))
    writer = PdfWriter(clone_from=reader)
    writer.encrypt("user-password")
    buffer = io.BytesIO()
    writer.write(buffer)
    return buffer.getvalue()


# ---------------------------------------------------------------------------
# 单元测试
# ---------------------------------------------------------------------------


class DocumentExtractorUnitTest(unittest.TestCase):
    # ---- DOCX（保持 E.3-A 既有行为，不回归）----

    def test_docx_paragraphs_are_extracted_with_line_breaks(self) -> None:
        content = _minimal_docx(paragraphs=["张三", "后端工程师", "六年经验"])
        self.assertEqual("张三\n后端工程师\n六年经验", document_extractor.extract(content, "docx"))

    def test_docx_tables_are_extracted(self) -> None:
        content = _minimal_docx(
            paragraphs=["教育经历"],
            table_rows=[["学校", "专业"], ["重庆工程学院", "计算机科学与技术"]],
        )
        text = document_extractor.extract(content, "docx")
        self.assertIn("教育经历", text)
        self.assertIn("学校 | 专业", text)
        self.assertIn("重庆工程学院 | 计算机科学与技术", text)

    def test_docx_empty_document_is_reported_as_empty_text(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(_minimal_docx(paragraphs=["   "]), "docx")
        self.assertEqual("empty_text", ctx.exception.reason)

    def test_docx_damaged_zip_is_reported_as_damaged_file(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"PK\x03\x04not-a-real-zip", "docx")
        self.assertEqual("damaged_file", ctx.exception.reason)

    def test_docx_mismatch_is_rejected(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"plain text pretending to be docx", "docx")
        self.assertEqual("content_type_mismatch", ctx.exception.reason)

    def test_docx_zip_without_document_xml_is_damaged(self) -> None:
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("word/other.xml", "<x/>")
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(buffer.getvalue(), "docx")
        self.assertEqual("damaged_file", ctx.exception.reason)

    # ---- PDF（U-1）----

    def test_pdf_single_page_text(self) -> None:
        text = document_extractor.extract(_build_pdf(["Senior Backend Engineer"]), "pdf")
        self.assertIn("Senior Backend Engineer", text)

    def test_pdf_multi_page_keeps_page_separation(self) -> None:
        pdf = _build_pdf(["Page one content", "Page two content"])
        text = document_extractor.extract(pdf, "pdf")
        self.assertIn("Page one content", text)
        self.assertIn("Page two content", text)
        self.assertIn("\n\n", text)  # 页间以空行分隔

    def test_pdf_blank_page_is_empty_text_not_fake_success(self) -> None:
        # 无内容流文本 ≈ 纯图片扫描件：必须明确"无可提取文本"，绝不宣称 OCR
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(_build_pdf([""]), "pdf")
        self.assertEqual("empty_text", ctx.exception.reason)

    def test_pdf_encrypted_requires_password(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(_encrypted_pdf(), "pdf")
        self.assertEqual("encrypted_pdf", ctx.exception.reason)

    def test_pdf_corrupted_is_damaged(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"%PDF-1.7\nthis is not a real pdf body", "pdf")
        self.assertEqual("damaged_file", ctx.exception.reason)

    def test_pdf_fake_content_is_rejected(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"not a pdf at all", "pdf")
        self.assertEqual("content_type_mismatch", ctx.exception.reason)

    def test_pdf_oversize_is_rejected_before_parsing(self) -> None:
        oversized = b"%PDF-" + b"\x00" * document_extractor.MAX_FILE_BYTES
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(oversized, "pdf")
        self.assertEqual("file_too_large", ctx.exception.reason)

    # ---- TXT ----

    def test_txt_utf8_text_is_extracted_and_newlines_normalized(self) -> None:
        text = document_extractor.extract(
            "熟悉 Java\r\n熟悉 PostgreSQL\r\n".encode("utf-8"), "txt"
        )
        self.assertEqual("熟悉 Java\n熟悉 PostgreSQL", text)

    def test_txt_bom_is_stripped(self) -> None:
        self.assertEqual("Hello", document_extractor.extract(b"\xef\xbb\xbfHello", "txt"))

    def test_txt_invalid_utf8_is_rejected(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"\xff\xfe\x00H", "txt")
        self.assertEqual("content_type_mismatch", ctx.exception.reason)

    def test_txt_blank_is_empty_text(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"   \n\n", "txt")
        self.assertEqual("empty_text", ctx.exception.reason)

    # ---- 通用 ----

    def test_empty_file_is_rejected(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"", "docx")
        self.assertEqual("empty_file", ctx.exception.reason)

    def test_unknown_type_is_rejected(self) -> None:
        with self.assertRaises(DocumentExtractionError) as ctx:
            document_extractor.extract(b"%PDF-1.7", "rtf")
        self.assertEqual("unsupported_file_type", ctx.exception.reason)

    def test_detect_type_from_filename(self) -> None:
        self.assertEqual("pdf", document_extractor.detect_type("简历.PDF"))
        self.assertEqual("docx", document_extractor.detect_type("resume.docx"))
        self.assertEqual("txt", document_extractor.detect_type("resume.txt"))
        with self.assertRaises(DocumentExtractionError):
            document_extractor.detect_type("resume.doc")
        with self.assertRaises(DocumentExtractionError):
            document_extractor.detect_type(None)

    def test_supported_types_include_txt(self) -> None:
        self.assertEqual(("pdf", "docx", "txt"), document_extractor.SUPPORTED_TYPES)

    def test_size_limit_is_10_mib(self) -> None:
        """U-5：解析层上限必须与 Spring 的 10 MiB 完全一致。"""
        self.assertEqual(10 * 1024 * 1024, document_extractor.MAX_FILE_BYTES)


# ---------------------------------------------------------------------------
# HTTP 测试
# ---------------------------------------------------------------------------


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class DocumentHttpTest(unittest.TestCase):
    server: uvicorn.Server
    thread: threading.Thread
    port: int
    _enabled: bool
    _secret: SecretStr | None

    @classmethod
    def setUpClass(cls) -> None:
        cls._enabled = settings.internal_hmac_enabled
        cls._secret = settings.internal_hmac_secret
        settings.internal_hmac_enabled = True
        settings.internal_hmac_secret = SecretStr(TEST_SECRET)
        internal_auth.reset_nonces_for_tests()

        cls.port = _free_port()
        config = uvicorn.Config(app, host="127.0.0.1", port=cls.port,
                                log_level="warning", access_log=False)
        cls.server = uvicorn.Server(config)
        cls.thread = threading.Thread(target=cls.server.run, daemon=True)
        cls.thread.start()
        deadline = time.time() + 15
        while not cls.server.started and time.time() < deadline:
            time.sleep(0.05)
        if not cls.server.started:
            raise RuntimeError("uvicorn 未能在 15 秒内启动")

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.should_exit = True
        cls.thread.join(timeout=10)
        settings.internal_hmac_enabled = cls._enabled
        settings.internal_hmac_secret = cls._secret
        internal_auth.reset_nonces_for_tests()

    def _post(self, content: bytes, file_type: str, *, signed: bool = True) -> tuple[int, dict]:
        headers = {"Content-Type": "application/octet-stream"}
        if signed:
            timestamp = str(int(time.time()))
            nonce = uuid.uuid4().hex
            user_id = "7"
            headers.update(
                {
                    HEADER_TIMESTAMP: timestamp,
                    HEADER_NONCE: nonce,
                    HEADER_USER_ID: user_id,
                    HEADER_SIGNATURE: sign(
                        TEST_SECRET, "POST", PATH, timestamp, nonce, content, user_id
                    ),
                }
            )
        request = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{PATH}?fileType={file_type}",
            data=content,
            headers=headers,
            method="POST",
        )
        try:
            with _OPENER.open(request, timeout=10) as response:
                return response.status, json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read().decode("utf-8"))

    def test_unsigned_request_is_rejected(self) -> None:
        status, body = self._post(_minimal_docx(paragraphs=["张三"]), "docx", signed=False)
        self.assertEqual(503, status)
        self.assertEqual(9002, body["code"])

    def test_docx_returns_extracted_text(self) -> None:
        status, body = self._post(_minimal_docx(paragraphs=["张三", "后端工程师"]), "docx")
        self.assertEqual(200, status)
        self.assertEqual("succeeded", body["status"])
        self.assertIn("张三", body["text"])

    def test_pdf_returns_extracted_text(self) -> None:
        status, body = self._post(_build_pdf(["Backend Engineer", "Six years"]), "pdf")
        self.assertEqual(200, status)
        self.assertEqual("succeeded", body["status"])
        self.assertIn("Backend Engineer", body["text"])

    def test_txt_returns_extracted_text(self) -> None:
        status, body = self._post("熟悉 Java\n".encode("utf-8"), "txt")
        self.assertEqual(200, status)
        self.assertEqual("succeeded", body["status"])
        self.assertIn("熟悉 Java", body["text"])

    def test_encrypted_pdf_returns_failed_with_reason(self) -> None:
        status, body = self._post(_encrypted_pdf(), "pdf")
        self.assertEqual(200, status)
        self.assertEqual("failed", body["status"])
        self.assertEqual("encrypted_pdf", body["reason"])

    def test_fake_pdf_returns_422(self) -> None:
        status, body = self._post(b"definitely not a pdf", "pdf")
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_oversize_returns_422(self) -> None:
        oversized = b"%PDF-" + b"\x00" * document_extractor.MAX_FILE_BYTES
        status, body = self._post(oversized, "pdf")
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_unsupported_type_parameter_returns_422(self) -> None:
        status, body = self._post(b"whatever", "rtf")
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_empty_docx_returns_failed_status(self) -> None:
        status, body = self._post(_minimal_docx(paragraphs=["  "]), "docx")
        self.assertEqual(200, status)
        self.assertEqual("failed", body["status"])
        self.assertEqual("empty_text", body["reason"])


if __name__ == "__main__":
    unittest.main()
