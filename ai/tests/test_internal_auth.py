"""内部 HMAC 鉴权测试（E.4-A）。

重点验证**顺序**与**失败关闭**：

- 未启用 / 未配置密钥 → 任何调用都拒绝（不允许"没配好就放行"）；
- 签名错误 → 拒绝，且**不消耗 nonce**（否则无效签名可挤掉合法请求）；
- 时间戳超窗 → 拒绝；
- 同一 nonce 重放 → 拒绝；
- 只有全部通过后才返回可信 userId。

密钥为**测试专用常量**，不写入任何配置文件，也不是生产密钥。
"""

from __future__ import annotations

import time
import unittest
import uuid

from pydantic import SecretStr

from app.core import internal_auth
from app.core.config import settings
from app.core.internal_auth import (
    HEADER_NONCE,
    HEADER_SIGNATURE,
    HEADER_TIMESTAMP,
    HEADER_USER_ID,
    sign,
    verify_and_consume,
)
from app.core.trust import InternalCallerNotVerified

TEST_SECRET = "e4a-test-secret-not-a-production-key"


def _headers(
    *,
    method: str = "POST",
    path: str = "/api/v1/matches/requirements",
    body: bytes = b"{}",
    user_id: str = "7",
    nonce: str | None = None,
    timestamp: str | None = None,
    secret: str = TEST_SECRET,
    signature: str | None = None,
) -> dict[str, str]:
    nonce = nonce or uuid.uuid4().hex
    timestamp = timestamp or str(int(time.time()))
    return {
        HEADER_TIMESTAMP: timestamp,
        HEADER_NONCE: nonce,
        HEADER_USER_ID: user_id,
        HEADER_SIGNATURE: signature
        or sign(secret, method, path, timestamp, nonce, body, user_id),
    }


class InternalAuthTest(unittest.TestCase):
    def setUp(self) -> None:
        self._enabled = settings.internal_hmac_enabled
        self._secret = settings.internal_hmac_secret
        self._skew = settings.internal_hmac_max_skew_seconds
        settings.internal_hmac_enabled = True
        settings.internal_hmac_secret = SecretStr(TEST_SECRET)
        settings.internal_hmac_max_skew_seconds = 300
        internal_auth.reset_nonces_for_tests()

    def tearDown(self) -> None:
        settings.internal_hmac_enabled = self._enabled
        settings.internal_hmac_secret = self._secret
        settings.internal_hmac_max_skew_seconds = self._skew
        internal_auth.reset_nonces_for_tests()

    def test_valid_signature_returns_trusted_identity(self) -> None:
        caller = verify_and_consume(
            _headers(), "POST", "/api/v1/matches/requirements", b"{}"
        )
        self.assertEqual(7, caller.user_id)

    def test_disabled_authentication_rejects_everything(self) -> None:
        settings.internal_hmac_enabled = False
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(_headers(), "POST", "/api/v1/matches/requirements", b"{}")

    def test_missing_secret_rejects_everything(self) -> None:
        settings.internal_hmac_secret = None
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(_headers(), "POST", "/api/v1/matches/requirements", b"{}")

    def test_bad_signature_is_rejected(self) -> None:
        headers = _headers()
        headers[HEADER_SIGNATURE] = "0" * 64
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(headers, "POST", "/api/v1/matches/requirements", b"{}")

    def test_bad_signature_does_not_consume_nonce(self) -> None:
        """关键顺序约束：无效签名不得消耗 nonce（否则可用于拒绝服务）。"""
        nonce = uuid.uuid4().hex
        timestamp = str(int(time.time()))
        forged = _headers(nonce=nonce, timestamp=timestamp, signature="f" * 64)
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(forged, "POST", "/api/v1/matches/requirements", b"{}")

        legit = _headers(nonce=nonce, timestamp=timestamp)
        caller = verify_and_consume(legit, "POST", "/api/v1/matches/requirements", b"{}")
        self.assertEqual(7, caller.user_id)

    def test_replayed_nonce_is_rejected(self) -> None:
        headers = _headers()
        verify_and_consume(headers, "POST", "/api/v1/matches/requirements", b"{}")
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(headers, "POST", "/api/v1/matches/requirements", b"{}")

    def test_expired_timestamp_is_rejected(self) -> None:
        stale = str(int(time.time()) - 3600)
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(
                _headers(timestamp=stale), "POST", "/api/v1/matches/requirements", b"{}"
            )

    def test_missing_header_is_rejected(self) -> None:
        headers = _headers()
        del headers[HEADER_USER_ID]
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(headers, "POST", "/api/v1/matches/requirements", b"{}")

    def test_body_tampering_is_rejected(self) -> None:
        headers = _headers(body=b'{"jdText":"a"}')
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(
                headers, "POST", "/api/v1/matches/requirements", b'{"jdText":"b"}'
            )

    def test_user_id_is_bound_to_signature(self) -> None:
        """userId 换掉但签名不变 → 拒绝（userId 不可被单独篡改）。"""
        headers = _headers(user_id="7")
        headers[HEADER_USER_ID] = "8"
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(headers, "POST", "/api/v1/matches/requirements", b"{}")

    def test_non_positive_user_id_is_rejected(self) -> None:
        with self.assertRaises(InternalCallerNotVerified):
            verify_and_consume(
                _headers(user_id="0"), "POST", "/api/v1/matches/requirements", b"{}"
            )


class HeaderContractTest(unittest.TestCase):
    """头部名必须与 Spring `InternalCallSigner.HEADER_*` 逐字一致（小写化后）。

    背景：曾出现 Python `x-jobpilot-user-id` 与 Java `X-JobPilot-UserId`
    （小写化 `x-jobpilot-userid`）不一致，导致所有真实签名调用 503/9002。
    """

    def test_header_names_match_spring_contract(self) -> None:
        self.assertEqual("x-jobpilot-timestamp", HEADER_TIMESTAMP)
        self.assertEqual("x-jobpilot-nonce", HEADER_NONCE)
        self.assertEqual("x-jobpilot-userid", HEADER_USER_ID)
        self.assertEqual("x-jobpilot-signature", HEADER_SIGNATURE)


if __name__ == "__main__":
    unittest.main()
