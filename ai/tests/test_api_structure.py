"""路由结构与能力清单测试（E.2-A3）。

路由清单通过 OpenAPI 文档获取，而不是遍历 `app.routes`：
当前 FastAPI 版本把 include 的子路由表示为 `_IncludedRouter` 包装对象，
直接读 `route.path` 会拿到空串。OpenAPI 的 `paths` 是稳定契约，
也顺便验证了这些路由确实被文档化。
"""

from __future__ import annotations

import unittest

from app.api.routes.health import ready
from app.api.routes.meta import capabilities
from app.core.errors import FeatureNotImplemented
from app.main import app


class RouteStructureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.paths = set(app.openapi()["paths"].keys())

    def test_legacy_health_is_preserved(self) -> None:
        """既有 /health 必须仍然存在（探活配置不应被破坏）。"""
        self.assertIn("/health", self.paths)

    def test_versioned_endpoints_use_api_v1_prefix(self) -> None:
        self.assertIn("/api/v1/health", self.paths)
        self.assertIn("/api/v1/ready", self.paths)
        self.assertIn("/api/v1/capabilities", self.paths)

    def test_no_fake_business_endpoints(self) -> None:
        """不得存在"看起来能生成/核验/投递"的端点；已实现的提取/要求端点须在白名单内。"""
        allowed = {
            # E.3-A：文档文本提取
            "/api/v1/documents/extract",
            # E.4-A：职位要求结构化提取（需内部 HMAC 签名）
            "/api/v1/matches/requirements",
            # E.5-C：简历候选事实抽取（需内部 HMAC 签名）
            "/api/v1/resumes/facts/extract",
            # E.6-B1-c：结构化材料事实选择（只返回 Claim ID；需内部 HMAC）
            "/api/v1/generation/materials",
            # T6：语义审查（只返回审查结论；需内部 HMAC；模型 NOT_CONFIGURED）
            "/api/v1/verification/semantic",
        }
        forbidden = ("parse", "generate", "verify", "apply")
        for path in self.paths:
            if not path.startswith("/api/v1") or path in allowed:
                continue
            for word in forbidden:
                self.assertNotIn(word, path, f"出现未实现的业务端点: {path}")

    def test_every_api_v1_path_is_documented(self) -> None:
        """所有 /api/v1 路由都应出现在 OpenAPI 中，避免存在"隐形接口"。"""
        documented = {path for path in self.paths if path.startswith("/api/v1")}
        self.assertEqual(
            {
                "/api/v1/health",
                "/api/v1/ready",
                "/api/v1/capabilities",
                # E.3-A：文档文本提取
                "/api/v1/documents/extract",
                # E.4-A：职位要求提取
                "/api/v1/matches/requirements",
                # E.5-C：简历候选事实抽取
                "/api/v1/resumes/facts/extract",
                # E.6-B1-c：结构化材料事实选择（只返回 Claim ID；模型 NOT_CONFIGURED）
                "/api/v1/generation/materials",
                # T6：语义审查（只返回审查结论；模型 NOT_CONFIGURED）
                "/api/v1/verification/semantic",
                # E.24-A：BYOK 模型连接测试（只返回类别化结论；需内部 HMAC）
                "/api/v1/providers/test",
            },
            documented,
        )


class ReadyEndpointTest(unittest.TestCase):
    def test_ready_fails_closed(self) -> None:
        """就绪检查必须显式拒绝，而不是返回虚假的 READY。"""
        with self.assertRaises(FeatureNotImplemented) as ctx:
            ready()
        self.assertEqual("readiness", ctx.exception.feature)


class CapabilitiesTest(unittest.TestCase):
    def test_only_documented_capabilities_are_implemented(self) -> None:
        """`implemented=True` 必须与真实实现及测试一一对应。"""
        payload = capabilities()
        self.assertTrue(payload.items, "能力清单不应为空")
        implemented = {item.name for item in payload.items if item.implemented}
        self.assertEqual(
            {
                # E.3-A / E.3-A1：DOCX + PDF 文本提取
                "document_text_extraction",
                # E.4-A：职位要求结构化提取
                "job_requirement_extraction",
                # E.5-C：简历候选事实抽取（确定性规则基线；真实模型 NOT_CONFIGURED）
                "resume_fact_extraction",
                # E.4-A：内部 HMAC 鉴权
                "internal_authentication",
            },
            implemented,
        )

    def test_real_model_extraction_is_declared_not_configured(self) -> None:
        """大模型语义抽取必须显式声明未实现，不得把规则抽取冒充模型能力。"""
        payload = capabilities()
        by_name = {item.name: item for item in payload.items}
        self.assertFalse(by_name["resume_fact_llm_extraction"].implemented)
        self.assertIn("NOT_CONFIGURED", by_name["resume_fact_llm_extraction"].note)

    def test_api_version_matches_prefix(self) -> None:
        self.assertEqual("/api/v1", capabilities().api_version)


if __name__ == "__main__":
    unittest.main()
