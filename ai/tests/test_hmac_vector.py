"""HMAC 跨语言固定向量测试（E.4-B）。

与 Java 侧 `HmacVectorTest` 使用**完全相同**的输入与期望值：

    secret    = e4b-vector-secret
    method    = POST
    path      = /api/v1/matches/requirements
    timestamp = 1795800000
    nonce     = 0123456789abcdef0123456789abcdef
    body      = {"jdText":"熟悉 Java"}（UTF-8）
    userId    = 7
    期望签名   = 004196b1b6379c62e9296b2bf8604cd287ce6528486e71e2730113c248e46920

两端任一侧改了大小写、编码、字段顺序、换行或摘要算法，这个常量就对不上。
"""

from __future__ import annotations

import hashlib
import unittest

from app.core.internal_auth import canonical_string, sign

SECRET = "e4b-vector-secret"
METHOD = "POST"
PATH = "/api/v1/matches/requirements"
TIMESTAMP = "1795800000"
NONCE = "0123456789abcdef0123456789abcdef"
USER_ID = "7"
BODY = '{"jdText":"熟悉 Java"}'.encode("utf-8")

BODY_SHA256 = "ce91e26d1f6f4ca3b75272e476e1af3c69cba8f604285b2747234e91dc1bbd31"
EXPECTED_SIGNATURE = "004196b1b6379c62e9296b2bf8604cd287ce6528486e71e2730113c248e46920"


class HmacVectorTest(unittest.TestCase):
    def test_signature_matches_shared_vector(self) -> None:
        self.assertEqual(
            EXPECTED_SIGNATURE,
            sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, BODY, USER_ID),
        )

    def test_body_digest_is_lowercase_hex(self) -> None:
        self.assertEqual(BODY_SHA256, hashlib.sha256(BODY).hexdigest())

    def test_canonical_string_field_order(self) -> None:
        self.assertEqual(
            "\n".join([METHOD, PATH, TIMESTAMP, NONCE, BODY_SHA256, USER_ID]),
            canonical_string(METHOD, PATH, TIMESTAMP, NONCE, BODY, USER_ID),
        )

    def test_method_is_normalised_to_uppercase(self) -> None:
        self.assertEqual(
            EXPECTED_SIGNATURE,
            sign(SECRET, "post", PATH, TIMESTAMP, NONCE, BODY, USER_ID),
        )

    def test_path_with_query_differs(self) -> None:
        self.assertNotEqual(
            EXPECTED_SIGNATURE,
            sign(SECRET, METHOD, PATH + "?x=1", TIMESTAMP, NONCE, BODY, USER_ID),
        )

    def test_user_id_is_bound(self) -> None:
        self.assertNotEqual(
            EXPECTED_SIGNATURE,
            sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, BODY, "8"),
        )

    def test_body_tampering_changes_signature(self) -> None:
        self.assertNotEqual(
            EXPECTED_SIGNATURE,
            sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, BODY + b" ", USER_ID),
        )

    def test_signature_is_64_lowercase_hex(self) -> None:
        signature = sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, BODY, USER_ID)
        self.assertRegex(signature, r"^[0-9a-f]{64}$")

    def test_empty_body_is_well_defined(self) -> None:
        empty = sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, b"", USER_ID)
        self.assertRegex(empty, r"^[0-9a-f]{64}$")
        self.assertEqual(empty, sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, b"", USER_ID))


if __name__ == "__main__":
    unittest.main()
