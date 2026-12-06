"""简历事实抽取 HTTP 契约测试（E.5-C）。

起临时 uvicorn（项目未安装 httpx），用 urllib 发**已签名**的请求：

- 未签名 → 503 + 业务码 9002（fail-closed，不降级放行）；
- 签名正确 → 200 + camelCase 字段 + 证据可逐字回溯 + modelStatus=NOT_CONFIGURED；
- 空/超限文本与未知字段 → 422（不回显正文）。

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
from app.core.internal_auth import (
    HEADER_NONCE,
    HEADER_SIGNATURE,
    HEADER_TIMESTAMP,
    HEADER_USER_ID,
    sign,
)
from app.main import app

TEST_SECRET = "e5c-test-secret-not-a-production-key"
PATH = "/api/v1/resumes/facts/extract"

_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class ResumeFactsHttpTest(unittest.TestCase):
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
        headers = {"Content-Type": "application/json"}
        if signed:
            timestamp = str(int(time.time()))
            nonce = uuid.uuid4().hex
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
        status, body = self._post({"resumeText": "专业技能：\n熟悉 Java"}, signed=False)
        self.assertEqual(503, status)
        self.assertEqual(9002, body["code"])

    def test_signed_request_returns_verbatim_candidates(self) -> None:
        text = "专业技能：\n熟悉 Java 与 Spring Boot\n工作经历：\n6 年后端开发经验\n"
        status, body = self._post({"resumeText": text})
        self.assertEqual(200, status)
        self.assertEqual("rules-resume-2", body["extractorVersion"])
        self.assertFalse(body["realModel"])
        self.assertEqual("NOT_CONFIGURED", body["modelStatus"])
        self.assertTrue(body["candidates"])
        for item in body["candidates"]:
            evidence = item["evidenceText"]
            start, end = item["startOffset"], item["endOffset"]
            self.assertEqual(end - start, len(evidence))
            self.assertEqual(text[start:end], evidence, "证据必须可逐字回溯")
            self.assertIsNone(item["page"])

    def test_replayed_nonce_is_rejected(self) -> None:
        payload = json.dumps(
            {"resumeText": "专业技能：\n熟悉 Java"}, ensure_ascii=False
        ).encode("utf-8")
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

    def test_empty_resume_text_is_rejected(self) -> None:
        status, body = self._post({"resumeText": ""})
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_unknown_field_is_rejected(self) -> None:
        status, body = self._post({"resumeText": "熟悉 Java", "userId": "999"})
        self.assertEqual(422, status)
        self.assertEqual(1001, body["code"])

    def test_response_does_not_echo_credentials(self) -> None:
        status, body = self._post({"resumeText": "专业技能：\n熟悉 Java"})
        self.assertEqual(200, status)
        serialized = json.dumps(body, ensure_ascii=False)
        self.assertNotIn(TEST_SECRET, serialized)


if __name__ == "__main__":
    unittest.main()
