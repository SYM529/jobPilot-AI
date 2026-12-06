"""Pydantic Schema 测试（E.2-A3）：类型、必填、额外字段策略。"""

from __future__ import annotations

import unittest

from pydantic import ValidationError

from app.schemas.capabilities import CapabilitiesResponse, CapabilityItem
from app.schemas.common import ErrorResponse, FieldViolation
from app.schemas.health import ApiHealthResponse, LegacyHealthResponse


class ExtraFieldPolicyTest(unittest.TestCase):
    def test_health_rejects_unknown_field(self) -> None:
        """额外字段必须被拒绝，避免调用方误传被静默忽略。"""
        with self.assertRaises(ValidationError):
            ApiHealthResponse(status="ok", service="s", time="2026-01-01T00:00:00Z", extra=1)

    def test_error_response_rejects_unknown_field(self) -> None:
        with self.assertRaises(ValidationError):
            ErrorResponse(code=1, message="m", hint="x")


class RequiredFieldTest(unittest.TestCase):
    def test_legacy_health_requires_all_fields(self) -> None:
        with self.assertRaises(ValidationError):
            LegacyHealthResponse(status="ok", service="s")  # type: ignore[call-arg]

    def test_capability_requires_note(self) -> None:
        with self.assertRaises(ValidationError):
            CapabilityItem(name="x", implemented=False)  # type: ignore[call-arg]


class TypeTest(unittest.TestCase):
    def test_implemented_must_be_bool(self) -> None:
        """字符串 "false" 不得被当作 False 接受（避免隐式转换造成误判）。"""
        with self.assertRaises(ValidationError):
            CapabilityItem(name="x", implemented="false", note="n")  # type: ignore[arg-type]

    def test_details_are_typed(self) -> None:
        payload = ErrorResponse(
            code=1001,
            message="请求参数校验失败",
            details=[FieldViolation(field="name", reason="不能为空")],
        )
        restored = payload.model_dump()
        self.assertEqual("name", restored["details"][0]["field"])


class DefaultTest(unittest.TestCase):
    def test_details_defaults_to_empty_list(self) -> None:
        payload = ErrorResponse(code=5000, message="服务内部错误")
        self.assertEqual([], payload.details)

    def test_capabilities_requires_items(self) -> None:
        with self.assertRaises(ValidationError):
            CapabilitiesResponse(api_version="/api/v1")  # type: ignore[call-arg]


if __name__ == "__main__":
    unittest.main()
