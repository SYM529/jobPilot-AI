"""BYOK（E.24-A）：用户自带模型凭据的 AI 侧单元测试。

不连接真实模型：复用本机临时 HTTP 服务模拟 `/chat/completions`。

验证重点：
- 请求携带 credential 时使用**用户自己的** key / model / base_url；
- 凭据不会写进全局状态（连续两次不同用户的调用互不串味）；
- 私网/环回地址被拒绝（SSRF 防线）；
- 401/403 → ProviderAuthFailed（9006）；非法地址 → CredentialRejected（9007）；
- 不带 credential 时保持旧行为（NOT_CONFIGURED）。
"""

from __future__ import annotations

import json
import os
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from pydantic import SecretStr

from app.core.config import settings
from app.schemas.credential import AiCredential
from app.services import provider_factory, semantic_reviewer


class _Handler(BaseHTTPRequestHandler):
    status = 200
    body = b"{}"
    captured: dict[str, Any] = {}

    def do_POST(self) -> None:  # noqa: N802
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
    return json.dumps(
        {"choices": [{"message": {"role": "assistant", "content": content}}]},
        ensure_ascii=False,
    ).encode("utf-8")


def _review_json(status: str = "CLEAN") -> str:
    return json.dumps({"status": status, "issues": [], "note": "审查完成"}, ensure_ascii=False)


class ByokCredentialTest(unittest.TestCase):
    server: ThreadingHTTPServer
    thread: threading.Thread
    port: int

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
        self.original_allow_http = settings.credential_allow_http
        self.original_provider = settings.semantic_provider
        settings.credential_allow_http = True  # 仅测试环境允许本地 http
        settings.semantic_provider = "none"
        semantic_reviewer.reset_for_tests()
        semantic_reviewer.configure_from_env()
        _Handler.status = 200
        _Handler.body = _completion(_review_json())
        _Handler.captured = {}

    def tearDown(self) -> None:
        settings.credential_allow_http = self.original_allow_http
        settings.semantic_provider = self.original_provider
        semantic_reviewer.reset_for_tests()

    def _credential(self, *, model: str = "user-model", key: str = "sk-user") -> AiCredential:
        return AiCredential(
            provider="openai_compatible",
            base_url=f"http://127.0.0.1:{self.port}/v1",
            model=model,
            api_key=SecretStr(key),
        )

    def test_user_credential_is_used_for_review(self) -> None:
        result = semantic_reviewer.review(
            "resume", "正文", [("c1", "熟悉 Java")], credential=self._credential()
        )

        self.assertEqual("CLEAN", result.status)
        self.assertEqual("Bearer sk-user", _Handler.captured["authorization"])
        body = json.loads(_Handler.captured["body"].decode("utf-8"))
        self.assertEqual("user-model", body["model"])

    def test_credentials_do_not_leak_between_requests(self) -> None:
        semantic_reviewer.review("resume", "x", [("c", "y")], credential=self._credential(key="sk-alice"))
        semantic_reviewer.review("resume", "x", [("c", "y")], credential=self._credential(key="sk-bob"))

        self.assertEqual("Bearer sk-bob", _Handler.captured["authorization"])
        # 全局 provider 仍然是未配置：BYOK 不写全局状态
        self.assertFalse(semantic_reviewer.is_configured())

    def test_private_address_is_rejected(self) -> None:
        settings.credential_allow_http = False
        for url in ("https://127.0.0.1/v1", "https://10.0.0.5/v1", "https://169.254.169.254/v1"):
            with self.subTest(url=url):
                with self.assertRaises(provider_factory.CredentialRejected):
                    provider_factory.validate_base_url(url)

    def test_http_is_rejected_when_not_allowed(self) -> None:
        settings.credential_allow_http = False
        with self.assertRaises(provider_factory.CredentialRejected):
            provider_factory.validate_base_url("http://api.example.com/v1")

    def test_unknown_host_is_rejected(self) -> None:
        # allow_http=False 时才走公网校验；本用例显式关闭本地开发模式
        settings.credential_allow_http = False
        with self.assertRaises(provider_factory.CredentialRejected):
            provider_factory.validate_base_url("https://nonexistent-host.invalid/v1")

    def test_unsupported_provider_is_rejected(self) -> None:
        credential = AiCredential(
            provider="anthropic",
            base_url=f"http://127.0.0.1:{self.port}/v1",
            model="m",
            api_key=SecretStr("k"),
        )
        with self.assertRaises(provider_factory.CredentialRejected):
            provider_factory.config_from_credential(credential)

    def test_auth_failure_is_distinct_from_other_failures(self) -> None:
        _Handler.status = 401
        _Handler.body = b"{}"
        with self.assertRaises(provider_factory.ProviderAuthFailed):
            semantic_reviewer.review("resume", "x", [("c", "y")], credential=self._credential())

        _Handler.status = 500
        with self.assertRaises(semantic_reviewer.InvalidReview):
            semantic_reviewer.review("resume", "x", [("c", "y")], credential=self._credential())

    def test_without_credential_keeps_not_configured(self) -> None:
        with self.assertRaises(semantic_reviewer.ModelNotConfigured):
            semantic_reviewer.review("resume", "x", [("c", "y")])

    def test_secret_is_masked_in_repr(self) -> None:
        config = provider_factory.config_from_credential(self._credential(key="sk-super-secret"))
        self.assertNotIn("sk-super-secret", repr(config))
        self.assertNotIn("sk-super-secret", repr(self._credential(key="sk-super-secret")))


if __name__ == "__main__":
    unittest.main()
