"""职位要求提取测试（E.4-A）。

三组断言：

1. **分类与级别**：任职要求 → required；加分项 → preferred；职责 → responsibility；
2. **可追溯**：`jd_text[start_offset:end_offset] == raw_text`（逐字回溯，不是模型复述）；
3. **不发明**：原文没有的要求不会凭空出现；无法归类 → `other` + `uncertain=True`。

提取器是规则实现，测试因此可以精确到每一行的偏移。
"""

from __future__ import annotations

import unittest

from app.services import requirement_extractor

JD = """后端工程师（重庆）

岗位职责：
1. 负责招聘平台后端服务的设计与开发；
2. 参与微服务拆分与性能优化。

任职要求：
1. 本科及以上学历，计算机相关专业；
2. 3 年以上 Java 开发经验；
3. 熟悉 Spring Boot、MySQL、Redis；
4. 具备良好的沟通能力。

加分项：
1. 有 Kubernetes 使用经验；
2. 了解 Kafka 消息队列。

工作地点：重庆市渝北区
"""


class RequirementExtractorTest(unittest.TestCase):
    def setUp(self) -> None:
        self.items = requirement_extractor.extract(JD)

    def test_extracts_requirements_at_all(self) -> None:
        self.assertGreaterEqual(len(self.items), 6)

    def test_offsets_point_to_verbatim_text(self) -> None:
        for item in self.items:
            self.assertEqual(
                item.raw_text,
                JD[item.start_offset : item.end_offset],
                f"偏移与原文不一致：{item.requirement_id}",
            )

    def test_required_and_preferred_are_distinguished(self) -> None:
        levels = {item.level for item in self.items}
        self.assertIn("required", levels)
        self.assertIn("preferred", levels)

        k8s = [item for item in self.items if "kubernetes" in item.keywords]
        self.assertTrue(k8s, "加分项中的 Kubernetes 应被提取")
        self.assertEqual("preferred", k8s[0].level)

    def test_experience_years_are_extracted(self) -> None:
        experience = [item for item in self.items if item.category == "experience"]
        self.assertTrue(experience)
        self.assertEqual(3, experience[0].years_required)

    def test_education_level_is_extracted(self) -> None:
        education = [item for item in self.items if item.category == "education"]
        self.assertTrue(education)
        self.assertEqual("本科", education[0].education_level)

    def test_skills_are_canonicalised(self) -> None:
        skill_items = [item for item in self.items if item.category == "skill"]
        self.assertTrue(skill_items, "技能行应被识别为 skill 类别")
        keywords = {keyword for item in skill_items for keyword in item.keywords}
        self.assertIn("spring boot", keywords)
        self.assertIn("mysql", keywords)
        self.assertIn("redis", keywords)
        # 规范化：SpringBoot / spring-boot 等别名统一到规范名
        aliased = requirement_extractor.extract("任职要求：熟悉SpringBoot")
        self.assertIn("spring boot", aliased[0].keywords)

    def test_location_section_is_classified(self) -> None:
        locations = [item for item in self.items if item.category == "location"]
        self.assertTrue(locations)
        self.assertTrue(any("重庆" in keyword for keyword in locations[0].keywords))

    def test_responsibilities_are_not_mixed_with_requirements(self) -> None:
        responsibilities = [item for item in self.items if item.category == "responsibility"]
        self.assertTrue(responsibilities, "职责章节应被识别")
        for item in responsibilities:
            self.assertEqual("unspecified", item.level)

    def test_original_text_is_never_invented(self) -> None:
        for item in self.items:
            self.assertIn(item.raw_text.strip()[:8], JD)

    def test_empty_input_yields_no_requirements(self) -> None:
        self.assertEqual([], requirement_extractor.extract(""))
        self.assertEqual([], requirement_extractor.extract("   \n  \n"))

    def test_unclassifiable_line_is_marked_uncertain(self) -> None:
        items = requirement_extractor.extract("团队氛围好，扁平化管理，下午茶丰富")
        self.assertTrue(items)
        self.assertEqual("other", items[0].category)
        self.assertTrue(items[0].uncertain)

    def test_requirement_ids_are_stable_and_unique(self) -> None:
        ids = [item.requirement_id for item in self.items]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertEqual(f"req-{1:03d}", ids[0])

    def test_duplicate_scan_runs_are_deterministic(self) -> None:
        again = requirement_extractor.extract(JD)
        self.assertEqual(
            [(i.requirement_id, i.raw_text, i.start_offset) for i in self.items],
            [(i.requirement_id, i.raw_text, i.start_offset) for i in again],
        )

    def test_heading_line_is_not_returned_as_requirement(self) -> None:
        raws = [item.raw_text for item in self.items]
        self.assertNotIn("任职要求", raws)
        self.assertNotIn("岗位职责", raws)


if __name__ == "__main__":
    unittest.main()
