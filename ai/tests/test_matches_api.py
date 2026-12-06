"""职位要求提取 HTTP 契约测试（E.4-A）。

起临时 uvicorn（项目未安装 httpx），用 urllib 发**已签名**的请求：

- 未签名 / 签名错误 → 503 + 业务码 9002（拒绝，而不是降级放行）；
- 签名正确 → 200 + camelCase 字段 + 偏移可回溯；
- 空 JD 文本 → 422（字段级错误，不回显正文）。

密钥为测试常量，只存在于测试进程内存中。
"""

from __future__ import annotations

import json
import socket
import threading
import time
import unittest
import urllib.error
import urllib.request
import uuid

import uvicorn
from pydantic import SecretStr

from app.core import internal_auth
from app.core.config import settings
from app.core.internal_auth import HEADER_NONCE, HEADER_SIGNATURE, HEADER_TIMESTAMP, HEADER_USER_ID, sign
from app.main import app

TEST_SECRET = "e4a-test-secret-not-a-production-key"
PATH = "/api/v1/matches/requirements"

_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class MatchesHttpTest(unittest.TestCase):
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
            raise RuntimeError("uvicorn 未能在 15 秒内启动")

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.should_exit = True
        cls.thread.join(timeout=10)
        settings.internal_hmac_enabled = cls._enabled
        settings.internal_hmac_secret = cls._secret
        internal_auth.reset_nonces_for_tests()

    def _post(self, body: dict, *, signed: bool = True, user_id: str = "7") -> tuple[int, dict]:
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        timestamp = str(int(time.time()))
        nonce = uuid.uuid4().hex
        headers = {"Content-Type": "application/json"}
        if signed:
            headers.update(
                {
                    HEADER_TIMESTAMP: timestamp,
                    HEADER_NONCE: nonce,
                    HEADER_USER_ID: user_id,
                    HEADER_SIGNATURE: sign(
                        TEST_SECRET, "POST", PATH, timestamp, nonce, payload, user_id
                    ),
                }
            )
        request = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{PATH}", data=payload, headers=headers, method="POST"
        )
        try:
            with _OPENER.open(request, timeout=10) as response:
                return response.status, json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read().decode("utf-8"))

    def test_unsigned_request_is_rejected_with_503(self) -> None:
        status, body = self._post({"jdText": "任职要求：熟悉 Java"}, signed=False)
        self.assertEqual(503, status)
        self.assertEqual(9002, body["code"])

    def test_signed_request_returns_requirements(self) -> None:
        jd = "任职要求：\n1. 熟悉 Java 与 Spring Boot；\n2. 3 年以上经验。"
        status, body = self._post({"jdText": jd})
        self.assertEqual(200, status)
        self.assertEqual("rules-mvp-1", body["extractorVersion"])
        self.assertTrue(body["requirements"])
        first = body["requirements"][0]
        self.assertEqual("skill", first["category"])
        self.assertEqual("required", first["level"])
        self.assertIn("java", first["keywords"])
        # camelCase 契约 + 原文可回溯
        self.assertEqual(first["rawText"], jd[first["startOffset"] : first["endOffset"]])

    def test_replayed_nonce_is_rejected(self) -> None:
        payload = json.dumps({"jdText": "任职要求：熟悉 Java"}, ensure_ascii=False).encode("utf-8")
        timestamp = str(int(time.time()))
        nonce = uuid.uuid4().hex
        headers = {
            "Content-Type": "application/json",
            HEADER_TIMESTAMP: timestamp,
            HEADER_NONCE: nonce,
            HEADER_USER_ID: "7",
            HEADER_SIGNATURE: sign(TEST_SECRET, "POST", PATH, timestamp, nonce, payload, "7"),
        }
        url = f"http://127.0.0.1:{self.port}{PATH}"

        def send() -> int:
            request = urllib.request.Request(url, data=payload, headers=headers, method="POST")
            try:
                with _OPENER.open(request, timeout=10) as response:
                    return response.status
            except urllib.error.HTTPError as error:
                return error.code

        self.assertEqual(200, send())
        self.assertEqual(503, send())

    def test_empty_jd_text_is_rejected(self) -> None:
        status, body = self._post({"jdText": ""})
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_unknown_field_is_rejected(self) -> None:
        status, body = self._post({"jdText": "任职要求：熟悉 Java", "userId": "999"})
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_response_does_not_echo_credentials(self) -> None:
        status, body = self._post({"jdText": "任职要求：熟悉 Java"})
        self.assertEqual(200, status)
        serialized = json.dumps(body, ensure_ascii=False)
        self.assertNotIn(TEST_SECRET, serialized)


if __name__ == "__main__":
    unittest.main()
