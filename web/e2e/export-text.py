"""E2E 辅助：从导出的 DOCX / PDF 提取纯文本，供内容语义断言使用。

- DOCX：ZIP 内的 word/document.xml，用标准库 zipfile + ElementTree 逐段取 w:t。
- PDF：pypdf 逐页 extract_text（pypdf 是 ai/requirements.txt 的正式依赖）。

用法：python export-text.py <文件路径> <docx|pdf>
输出：UTF-8 纯文本到 stdout（段落间换行）。
"""

import sys
import zipfile
import xml.etree.ElementTree as ET

WORD_NS = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}


def docx_text(path: str) -> str:
    with zipfile.ZipFile(path) as archive:
        root = ET.fromstring(archive.read("word/document.xml"))
    paragraphs = root.findall(".//w:p", WORD_NS)
    return "\n".join(
        "".join(node.text or "" for node in p.findall(".//w:t", WORD_NS))
        for p in paragraphs
    )


def pdf_text(path: str) -> str:
    from pypdf import PdfReader

    reader = PdfReader(path)
    return "\n".join(page.extract_text() or "" for page in reader.pages)


def main() -> None:
    if len(sys.argv) != 3:
        raise SystemExit("usage: export-text.py <path> <docx|pdf>")
    path, fmt = sys.argv[1], sys.argv[2].lower()
    text = docx_text(path) if fmt == "docx" else pdf_text(path) if fmt == "pdf" else ""
    if not text and fmt not in ("docx", "pdf"):
        raise SystemExit(f"unsupported format: {fmt}")
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stdout.write(text)


if __name__ == "__main__":
    main()
