"""T6 OpenAI 兼容 provider 单元测试。

不连接真实模型：在本机起一个临时 HTTP 服务模拟 `/chat/completions`，验证：

- 配置完整时 provider 可用，请求体包含 system 约束与用户数据；
- 合法 JSON / Markdown 围栏 JSON 都能解析；
- 非法 JSON、非 200、配置不完整 → 如实失败（InvalidReview / NOT_CONFIGURED）；
- 能力清单随 provider 配置动态变化。
"""

from __future__ import annotations

import json
import os
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from pydantic import SecretStr

from app.api.routes.meta import capabilities
from app.core.config import settings
from app.services import semantic_reviewer
from app.services.semantic_reviewer import InvalidReview, ModelNotConfigured, SemanticResult


class _Handler(BaseHTTPRequestHandler):
    status = 200
    body = b"{}"
    captured: dict[str, Any] = {}

    def do_POST(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler 约定
        length = int(self.headers.get("Content-Length", "0"))
        type(self).captured = {
            "path": self.path,
            "body": self.rfile.read(length),
            "authorization": self.headers.get("Authorization"),
        }
        self.send_response(type(self).status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(type(self).body)))
        self.end_headers()
        self.wfile.write(type(self).body)

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A003
        return


def _completion(content: str) -> bytes:
    payload = {
        "choices": [{"message": {"role": "assistant", "content": content}}]
    }
    return json.dumps(payload, ensure_ascii=False).encode("utf-8")


def _review_json(status: str = "CLEAN", issues: list[dict[str, Any]] | None = None) -> str:
    return json.dumps(
        {"status": status, "issues": issues or [], "note": "审查完成"},
        ensure_ascii=False,
    )


class SemanticProviderTest(unittest.TestCase):
    server: ThreadingHTTPServer
    thread: threading.Thread
    port: int
    original: tuple[Any, Any, Any, Any]

    @classmethod
    def setUpClass(cls) -> None:
        os.environ["NO_PROXY"] = "127.0.0.1,localhost"
        os.environ["no_proxy"] = "127.0.0.1,localhost"
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=5)

    def setUp(self) -> None:
        self.original = (
            settings.semantic_provider,
            settings.semantic_base_url,
            settings.semantic_api_key,
            settings.semantic_model,
        )
        semantic_reviewer.reset_for_tests()
        _Handler.status = 200
        _Handler.body = b"{}"
        _Handler.captured = {}

    def tearDown(self) -> None:
        semantic_reviewer.reset_for_tests()
        (
            settings.semantic_provider,
            settings.semantic_base_url,
            settings.semantic_api_key,
            settings.semantic_model,
        ) = self.original

    def _configure(self, *, model: str = "test-model") -> None:
        settings.semantic_provider = "openai_compatible"
        settings.semantic_base_url = f"http://127.0.0.1:{self.port}/v1"
        settings.semantic_api_key = SecretStr("sk-test")
        settings.semantic_model = model
        semantic_reviewer.configure_from_env()

    def test_valid_completion_is_parsed_and_request_contains_prompt(self) -> None:
        _Handler.body = _completion(_review_json())
        self._configure()

        result = semantic_reviewer.review(
            "resume", "正文内容", [("c1", "熟悉 Java")]
        )

        self.assertIsInstance(result, SemanticResult)
        self.assertEqual("CLEAN", result.status)
        self.assertEqual("CONFIGURED", semantic_reviewer.model_status())
        captured = _Handler.captured
        self.assertEqual("/v1/chat/completions", captured["path"])
        self.assertEqual("Bearer sk-test", captured["authorization"])
        request_body = json.loads(captured["body"].decode("utf-8"))
        self.assertEqual("test-model", request_body["model"])
        messages = request_body["messages"]
        self.assertIn("不可信数据", messages[0]["content"])
        self.assertIn("正文内容", messages[1]["content"])
        self.assertIn("熟悉 Java", messages[1]["content"])

    def test_markdown_fenced_json_is_accepted(self) -> None:
        _Handler.body = _completion("```json\n" + _review_json() + "\n```")
        self._configure()

        self.assertEqual("CLEAN", semantic_reviewer.review("cover", "x", [("c", "y")]).status)

    def test_invalid_json_is_rejected(self) -> None:
        _Handler.body = _completion("这不是 JSON")
        self._configure()

        with self.assertRaises(InvalidReview):
            semantic_reviewer.review("resume", "x", [("c", "y")])

    def test_http_error_is_rejected(self) -> None:
        _Handler.status = 500
        _Handler.body = b"{}"
        self._configure()

        with self.assertRaises(InvalidReview):
            semantic_reviewer.review("resume", "x", [("c", "y")])

    def test_incomplete_configuration_stays_not_configured(self) -> None:
        settings.semantic_provider = "openai_compatible"
        settings.semantic_base_url = ""
        settings.semantic_model = ""
        semantic_reviewer.configure_from_env()

        self.assertFalse(semantic_reviewer.is_configured())
        with self.assertRaises(ModelNotConfigured):
            semantic_reviewer.review("resume", "x", [("c", "y")])

    def test_capabilities_reflect_provider_state(self) -> None:
        before = {item.name: item for item in capabilities().items}
        self.assertFalse(before["semantic_verification"].implemented)

        _Handler.body = _completion(_review_json())
        self._configure()
        after = {item.name: item for item in capabilities().items}
        self.assertTrue(after["semantic_verification"].implemented)


if __name__ == "__main__":
    unittest.main()
