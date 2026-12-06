"""结构化材料生成 HTTP 契约测试（E.6-B1-c）。

起临时 uvicorn（项目未安装 httpx），用 urllib 发**已签名**的请求：

- 未签名 / 签名错误 / 过期时间戳 / nonce 重放 → 503 + 9002（拒绝，不降级）；
- 签名正确但真实模型未配置 → 503 + **9003（NOT_CONFIGURED）**，
  不返回空 Claim 列表冒充成功；
- 夹带自由文本字段（content/text）→ 422（`extra="forbid"`）；
- 注入测试 provider 后 → 200 + 只有 `orderedClaimIds`，响应中不存在任何正文；
- provider 输出违约（未知/重复 Claim）→ 502 + 9004（fail-closed）。

密钥与 provider 均为测试常量，只存在于测试进程内存中。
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
from app.services import material_selector

TEST_SECRET = "e6b1c-test-secret-not-a-production-key"
PATH = "/api/v1/generation/materials"

_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))

_BODY = {
    "kind": "resume",
    "slots": [
        {"claimId": "c_fam1_v1", "category": "skill"},
        {"claimId": "c_fam2_v1", "category": "experience"},
    ],
}


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class GenerationHttpTest(unittest.TestCase):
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
        material_selector.reset_for_tests()

    def setUp(self) -> None:
        material_selector.reset_for_tests()
        internal_auth.reset_nonces_for_tests()

    def _post(
        self,
        body: object,
        *,
        signed: bool = True,
        user_id: str = "7",
        timestamp: str | None = None,
        nonce: str | None = None,
    ) -> tuple[int, dict]:
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        stamp = timestamp or str(int(time.time()))
        token = nonce or uuid.uuid4().hex
        headers = {"Content-Type": "application/json"}
        if signed:
            headers.update(
                {
                    HEADER_TIMESTAMP: stamp,
                    HEADER_NONCE: token,
                    HEADER_USER_ID: user_id,
                    HEADER_SIGNATURE: sign(TEST_SECRET, "POST", PATH, stamp, token, payload, user_id),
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

    # ------------------------------------------------------------------
    # HMAC 安全
    # ------------------------------------------------------------------

    def test_unsigned_request_is_rejected(self) -> None:
        status, body = self._post(_BODY, signed=False)
        self.assertEqual(503, status)
        self.assertEqual(9002, body["code"])

    def test_bad_signature_is_rejected(self) -> None:
        payload = json.dumps(_BODY, ensure_ascii=False).encode("utf-8")
        stamp = str(int(time.time()))
        nonce = uuid.uuid4().hex
        headers = {
            "Content-Type": "application/json",
            HEADER_TIMESTAMP: stamp,
            HEADER_NONCE: nonce,
            HEADER_USER_ID: "7",
            HEADER_SIGNATURE: "0" * 64,
        }
        request = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{PATH}", data=payload, headers=headers, method="POST"
        )
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            _OPENER.open(request, timeout=10)
        self.assertEqual(503, ctx.exception.code)
        body = json.loads(ctx.exception.read().decode("utf-8"))
        self.assertEqual(9002, body["code"])

    def test_stale_timestamp_is_rejected(self) -> None:
        status, body = self._post(_BODY, timestamp=str(int(time.time()) - 3600))
        self.assertEqual(503, status)
        self.assertEqual(9002, body["code"])

    def test_replayed_nonce_is_rejected(self) -> None:
        stamp = str(int(time.time()))
        nonce = uuid.uuid4().hex
        first_status, _ = self._post(_BODY, timestamp=stamp, nonce=nonce)
        # 第一次因 NOT_CONFIGURED 返回 503/9003，但 nonce 已被消费
        self.assertEqual(503, first_status)
        second_status, second_body = self._post(_BODY, timestamp=stamp, nonce=nonce)
        self.assertEqual(503, second_status)
        self.assertEqual(9002, second_body["code"])

    # ------------------------------------------------------------------
    # NOT_CONFIGURED（生产唯一状态）
    # ------------------------------------------------------------------

    def test_not_configured_returns_9003(self) -> None:
        status, body = self._post(_BODY)
        self.assertEqual(503, status)
        self.assertEqual(9003, body["code"])
        self.assertIn("NOT_CONFIGURED", body["message"])
        # 不返回任何选择结果
        self.assertNotIn("orderedClaimIds", body)

    # ------------------------------------------------------------------
    # 严格结构校验（拒绝夹带自由文本）
    # ------------------------------------------------------------------

    def test_extra_free_text_field_rejected(self) -> None:
        body = dict(_BODY)
        body["content"] = "本人拥有 10 年经验，主导千亿级系统"
        status, payload = self._post(body)
        self.assertEqual(422, status)
        self.assertEqual(1001, payload["code"])
        fields = {item["field"] for item in payload["details"]}
        self.assertIn("content", fields)

    def test_bullet_text_field_rejected(self) -> None:
        body = {
            "kind": "resume",
            "slots": [{"claimId": "c1", "category": "skill", "text": "精通 Java"}],
        }
        status, payload = self._post(body)
        self.assertEqual(422, status)
        self.assertEqual(1001, payload["code"])

    def test_empty_slots_rejected(self) -> None:
        status, payload = self._post({"kind": "resume", "slots": []})
        self.assertEqual(422, status)
        self.assertEqual(1001, payload["code"])

    def test_invalid_kind_rejected(self) -> None:
        status, payload = self._post({"kind": "offer", "slots": [{"claimId": "c1"}]})
        self.assertEqual(422, status)
        self.assertEqual(1001, payload["code"])

    def test_slot_without_claim_id_rejected(self) -> None:
        status, payload = self._post({"kind": "resume", "slots": [{"category": "skill"}]})
        self.assertEqual(422, status)
        self.assertEqual(1001, payload["code"])

    # ------------------------------------------------------------------
    # 注入 provider 后的正常契约（仅测试注入，不是生产能力）
    # ------------------------------------------------------------------

    def test_configured_provider_returns_only_claim_ids(self) -> None:
        material_selector.set_provider_for_tests(
            lambda kind, claim_ids: list(reversed(list(claim_ids)))
        )
        status, body = self._post(_BODY)
        self.assertEqual(200, status)
        self.assertEqual(material_selector.GENERATOR_ID, body["generatorId"])
        self.assertEqual("CONFIGURED", body["modelStatus"])
        self.assertEqual(["c_fam2_v1", "c_fam1_v1"], body["orderedClaimIds"])
        # 响应只有三个字段，不存在任何正文/文本通道
        self.assertEqual({"generatorId", "modelStatus", "orderedClaimIds"}, set(body.keys()))

    def test_provider_unknown_claim_rejected(self) -> None:
        material_selector.set_provider_for_tests(lambda kind, claim_ids: ["c_unknown_v1"])
        status, body = self._post(_BODY)
        self.assertEqual(502, status)
        self.assertEqual(9004, body["code"])

    def test_provider_duplicate_claim_rejected(self) -> None:
        material_selector.set_provider_for_tests(
            lambda kind, claim_ids: ["c_fam1_v1", "c_fam1_v1"]
        )
        status, body = self._post(_BODY)
        self.assertEqual(502, status)
        self.assertEqual(9004, body["code"])

    def test_provider_text_output_rejected(self) -> None:
        # provider 试图返回正文（违反契约：只允许 Claim ID）
        material_selector.set_provider_for_tests(
            lambda kind, claim_ids: ["本人 10 年经验"]
        )
        status, body = self._post(_BODY)
        self.assertEqual(502, status)
        self.assertEqual(9004, body["code"])

    def test_response_does_not_echo_credentials(self) -> None:
        status, body = self._post(_BODY)
        self.assertEqual(503, status)
        serialized = json.dumps(body, ensure_ascii=False)
        self.assertNotIn(TEST_SECRET, serialized)


if __name__ == "__main__":
    unittest.main()
