"""信任边界测试（E.2-A3）。

核心断言：在内部 HMAC 鉴权实现之前，任何"取可信身份"的调用都必须**失败关闭**，
不允许出现"默认信任请求体里的 userId"这种实现。
"""

from __future__ import annotations

import unittest

from app.core import trust


class TrustBoundaryTest(unittest.TestCase):
    def test_require_verified_caller_fails_closed(self) -> None:
        with self.assertRaises(trust.InternalCallerNotVerified):
            trust.require_verified_internal_caller()

    def test_error_message_mentions_unimplemented(self) -> None:
        """错误消息应明确指出"尚未实现"，避免被误读为鉴权失败。"""
        with self.assertRaises(trust.InternalCallerNotVerified) as ctx:
            trust.require_verified_internal_caller()
        self.assertIn("尚未实现", str(ctx.exception))

    def test_no_trusted_user_context_schema_is_exposed(self) -> None:
        """本阶段不得存在可直接接受 userId 的可信身份模型。

        一旦有人新增了 `TrustedUser(user_id=...)` 之类可以被路由直接注入的模型，
        说明信任边界被绕过，测试应立即失败。
        """
        from app.schemas import common, health

        for module in (common, health):
            for name in dir(module):
                if name.startswith("_"):
                    continue
                obj = getattr(module, name)
                text = str(obj).lower()
                self.assertNotIn(
                    "trusteduser",
                    text,
                    f"{module.__name__}.{name} 似乎引入了可信用户模型",
                )


if __name__ == "__main__":
    unittest.main()
