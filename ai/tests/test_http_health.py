"""真实 HTTP 冒烟测试（E.2-A3）。

为什么要真起服务：`TestClient` 依赖 `httpx`，而本阶段禁止安装依赖。
这里改用 uvicorn 在 **127.0.0.1 的临时端口** 上起一个真实进程内服务器，
再用标准库 `urllib` 访问，并显式禁用代理（ProxyHandler({})），
因此不产生任何外部网络访问。
"""

from __future__ import annotations

import json
import socket
import threading
import time
import unittest
import urllib.error
import urllib.request

import uvicorn

from app.main import app

#: 显式禁用代理，避免系统代理把 127.0.0.1 请求转发出去。
_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def _free_loopback_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class HttpSmokeTest(unittest.TestCase):
    server: uvicorn.Server
    thread: threading.Thread
    port: int

    @classmethod
    def setUpClass(cls) -> None:
        cls.port = _free_loopback_port()
        config = uvicorn.Config(
            app, host="127.0.0.1", port=cls.port, log_level="warning", access_log=False
        )
        cls.server = uvicorn.Server(config)
        cls.thread = threading.Thread(target=cls.server.run, daemon=True)
        cls.thread.start()

        deadline = time.time() + 15
        while not cls.server.started and time.time() < deadline:
            time.sleep(0.05)
        if not cls.server.started:
            raise RuntimeError("uvicorn 未能在 15 秒内启动，HTTP 冒烟测试无法执行")

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.should_exit = True
        cls.thread.join(timeout=10)

    def _url(self, path: str) -> str:
        return f"http://127.0.0.1:{self.port}{path}"

    def _get_json(self, path: str) -> tuple[int, dict]:
        with _OPENER.open(self._url(path), timeout=5) as response:
            return response.status, json.loads(response.read().decode("utf-8"))

    def test_legacy_health_over_http(self) -> None:
        status, body = self._get_json("/health")
        self.assertEqual(200, status)
        self.assertEqual({"status", "service", "env"}, set(body.keys()))
        self.assertEqual("ok", body["status"])

    def test_versioned_health_over_http(self) -> None:
        status, body = self._get_json("/api/v1/health")
        self.assertEqual(200, status)
        self.assertEqual("ok", body["status"])
        self.assertTrue(body["time"].endswith("Z"))

    def test_ready_returns_501_over_http(self) -> None:
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            _OPENER.open(self._url("/api/v1/ready"), timeout=5)
        error = ctx.exception
        self.assertEqual(501, error.code)
        payload = json.loads(error.read().decode("utf-8"))
        self.assertEqual(9001, payload["code"])

    def test_unknown_path_returns_structured_404(self) -> None:
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            _OPENER.open(self._url("/api/v1/not-a-route"), timeout=5)
        error = ctx.exception
        self.assertEqual(404, error.code)
        payload = json.loads(error.read().decode("utf-8"))
        self.assertEqual(1005, payload["code"])
        self.assertIn("message", payload)
        self.assertIn("details", payload)

    def test_capabilities_reflects_implemented_features(self) -> None:
        status, body = self._get_json("/api/v1/capabilities")
        self.assertEqual(200, status)
        self.assertTrue(body["items"])
        by_name = {item["name"]: item for item in body["items"]}
        # 已实现的能力清单必须与真实代码一致（E.3-A 文本提取 / E.4-A 要求提取 /
        # E.5-C 简历候选事实抽取（规则基线）/ E.4-A 内部鉴权）
        implemented = {name for name, item in by_name.items() if item["implemented"]}
        self.assertEqual(
            {
                "document_text_extraction",
                "job_requirement_extraction",
                "resume_fact_extraction",
                "internal_authentication",
            },
            implemented,
        )
        self.assertFalse(by_name["job_matching"]["implemented"])


if __name__ == "__main__":
    unittest.main()
