"""健康检查测试（E.2-A3）：既有两个端点 + 版本化端点。"""

from __future__ import annotations

import unittest

from app.core.config import settings
from app.services.health_service import api_health, legacy_health, utc_now_iso


class LegacyHealthTest(unittest.TestCase):
    def test_fields_are_stable(self) -> None:
        """/health 的字段集合必须保持 status/service/env 三项。"""
        payload = legacy_health()
        self.assertEqual({"status", "service", "env"}, set(payload.model_dump().keys()))

    def test_status_is_ok(self) -> None:
        self.assertEqual("ok", legacy_health().status)

    def test_uses_configured_service_name(self) -> None:
        self.assertEqual(settings.app_name, legacy_health().service)


class ApiHealthTest(unittest.TestCase):
    def test_fields_are_expected(self) -> None:
        payload = api_health()
        self.assertEqual({"status", "service", "time"}, set(payload.model_dump().keys()))

    def test_time_is_utc_iso8601(self) -> None:
        """时间必须以 Z 结尾，避免前端按本地时区解析。"""
        value = api_health().time
        self.assertTrue(value.endswith("Z"), f"时间格式不合预期: {value}")
        self.assertIn("T", value)

    def test_utc_now_iso_is_monotonic_enough(self) -> None:
        first = utc_now_iso()
        second = utc_now_iso()
        self.assertLessEqual(first, second)


if __name__ == "__main__":
    unittest.main()
