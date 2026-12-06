"""配置加载的安全行为测试（E.2-A3）。

关注点不是"配置能读到"，而是"读到敏感项时不会泄露"。
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

from app.core.config import Settings, settings

_CONFIG_SOURCE = Path(__file__).resolve().parents[1] / "app" / "core" / "config.py"


class DefaultsAreSafeTest(unittest.TestCase):
    def test_no_secret_by_default(self) -> None:
        """密钥没有默认值：未配置时必须为 None，而不是某个占位字符串。"""
        self.assertIsNone(settings.internal_hmac_secret)

    def test_internal_auth_is_off_by_default(self) -> None:
        """鉴权默认关闭是安全默认；关闭时不得放行内部调用（见 trust 模块）。"""
        self.assertFalse(settings.internal_hmac_enabled)

    def test_api_prefix_is_versioned(self) -> None:
        self.assertEqual("/api/v1", settings.api_prefix)


class SecretMaskingTest(unittest.TestCase):
    def test_secret_is_masked_in_repr(self) -> None:
        """SecretStr 必须在 repr 中隐藏明文，防止日志/异常打印密钥。"""
        probe = Settings(internal_hmac_secret="should-not-appear-in-repr")
        self.assertNotIn("should-not-appear-in-repr", repr(probe))
        self.assertIsNotNone(probe.internal_hmac_secret)

    def test_secret_explicit_value_is_readable_only_on_demand(self) -> None:
        probe = Settings(internal_hmac_secret="abc123")
        assert probe.internal_hmac_secret is not None
        self.assertEqual("abc123", probe.internal_hmac_secret.get_secret_value())


class SourceHasNoHardcodedSecretTest(unittest.TestCase):
    def test_config_source_has_no_secret_literal(self) -> None:
        source = _CONFIG_SOURCE.read_text(encoding="utf-8")
        # 禁止把密钥直接赋成字符串字面量
        self.assertIsNone(
            re.search(r"internal_hmac_secret\s*=\s*[\"']", source),
            "config.py 中出现密钥字面量赋值",
        )
        # 常见密钥前缀（AWS / OpenAI / 通用 token）不应出现在配置源码里
        for marker in ("AKIA", "sk-", "BEGIN PRIVATE KEY"):
            self.assertNotIn(marker, source)

    def test_env_prefix_is_fixed(self) -> None:
        self.assertEqual("JOBPILOT_AI_", Settings.model_config["env_prefix"])


if __name__ == "__main__":
    unittest.main()
