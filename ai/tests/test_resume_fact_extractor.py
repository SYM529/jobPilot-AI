"""简历事实候选抽取单元测试（E.5-C）。

核心不变量：**每条候选的证据都是原文逐字片段**，偏移按构造即正确；
规则抽取器不编造页码（page=None）、不推断熟练程度/年限数字。
"""

from __future__ import annotations

import unittest

from app.services import resume_fact_extractor


class ResumeFactExtractorTest(unittest.TestCase):
    RESUME = (
        "张三\n"
        "zhangsan@example.com 13800138000\n"
        "专业技能：\n"
        "- 熟悉 Java 与 Spring Boot\n"
        "- 了解 MySQL 与 Redis\n"
        "工作经历：\n"
        "某科技公司 后端开发工程师\n"
        "6 年 Java 后端开发经验，负责订单系统\n"
        "教育经历：\n"
        "重庆工程学院 计算机科学与技术 本科\n"
        "证书：\n"
        "CET-6 大学英语六级证书\n"
    )

    def _extract(self, text: str) -> list[resume_fact_extractor.ResumeFactCandidate]:
        return resume_fact_extractor.extract(text)

    def test_every_evidence_is_verbatim_substring(self) -> None:
        candidates = self._extract(self.RESUME)
        self.assertTrue(candidates)
        for candidate in candidates:
            self.assertEqual(
                candidate.end_offset - candidate.start_offset,
                len(candidate.evidence_text),
                f"偏移长度不一致：{candidate}",
            )
            self.assertEqual(
                self.RESUME[
                    candidate.start_offset : candidate.end_offset
                ],
                candidate.evidence_text,
                f"证据不是原文逐字片段：{candidate}",
            )

    def test_section_lines_become_category_candidates(self) -> None:
        candidates = self._extract(self.RESUME)
        by_category: dict[str, list[str]] = {}
        for candidate in candidates:
            by_category.setdefault(candidate.category, []).append(candidate.fact_text)
        self.assertIn("熟悉 Java 与 Spring Boot", by_category.get("skill", []))
        self.assertIn("了解 MySQL 与 Redis", by_category.get("skill", []))
        self.assertIn("某科技公司 后端开发工程师", by_category.get("experience", []))
        self.assertIn(
            "重庆工程学院 计算机科学与技术 本科", by_category.get("education", [])
        )
        self.assertIn("CET-6 大学英语六级证书", by_category.get("certification", []))

    def test_years_experience_sentence_is_captured_verbatim(self) -> None:
        candidates = self._extract(self.RESUME)
        matches = [
            candidate
            for candidate in candidates
            if "6 年 Java 后端开发经验" in candidate.fact_text
        ]
        self.assertTrue(matches, "年限经验句应成为 experience 候选")
        self.assertEqual("experience", matches[0].category)
        # 整句逐字，不推断、不改写数字
        self.assertIn("负责订单系统", matches[0].fact_text)

    def test_skill_alias_scan_produces_canonical_fact(self) -> None:
        candidates = self._extract("日常使用 golang 与 docker。")
        skills = [candidate.fact_text for candidate in candidates
                  if candidate.category == "skill"]
        self.assertIn("go", skills)
        self.assertIn("docker", skills)

    def test_contact_lines_are_excluded(self) -> None:
        candidates = self._extract(self.RESUME)
        for candidate in candidates:
            self.assertNotIn("@", candidate.evidence_text)
            self.assertNotIn("13800138000", candidate.evidence_text)

    def test_page_is_always_none(self) -> None:
        for candidate in self._extract(self.RESUME):
            self.assertIsNone(candidate.page, "纯文本无页边界，不编造页码")

    def test_paragraph_is_1based_line_index_consistent_with_offset(self) -> None:
        # E.9-R1：段落序号 1-based —— 第一段是 1，不是 0
        candidates = self._extract(self.RESUME)
        self.assertTrue(candidates)
        for candidate in candidates:
            expected = self.RESUME.count("\n", 0, candidate.start_offset) + 1
            self.assertGreaterEqual(expected, 1)
            self.assertEqual(expected, candidate.paragraph)

    def test_first_line_paragraph_is_one(self) -> None:
        # E.9-R1：第一段 = 1（历史实现是 0，已按裁决改正）
        candidates = self._extract("熟悉 Java\n")
        self.assertTrue(candidates)
        for candidate in candidates:
            self.assertEqual(1, candidate.paragraph)

    def test_second_line_paragraph_is_two(self) -> None:
        # E.9-R1：每遇到一个新段落，paragraph 加 1
        candidates = self._extract("专业技能：\n熟悉 Java\n熟悉 Redis\n")
        by_fact = {candidate.fact_text: candidate.paragraph for candidate in candidates}
        self.assertEqual(2, by_fact["熟悉 Java"], "第 2 行应为第 2 段")
        self.assertEqual(3, by_fact["熟悉 Redis"], "第 3 行应为第 3 段")
        self.assertNotIn(0, set(by_fact.values()), "1-based：绝不出现第 0 段")

    def test_duplicate_candidates_are_deduplicated(self) -> None:
        text = "专业技能：\n熟悉 Java\n\n其他：\n熟悉 Java\n"
        candidates = self._extract(text)
        skill_facts = [
            candidate.fact_text for candidate in candidates
            if candidate.category == "skill" and candidate.fact_text == "熟悉 Java"
        ]
        self.assertEqual(1, len(skill_facts))

    def test_empty_text_yields_no_candidates(self) -> None:
        self.assertEqual([], self._extract(""))

    def test_extract_is_deterministic(self) -> None:
        first = self._extract(self.RESUME)
        second = self._extract(self.RESUME)
        self.assertEqual(first, second)

    def test_extractor_version_declared(self) -> None:
        self.assertEqual("rules-resume-2", resume_fact_extractor.EXTRACTOR_VERSION)
        self.assertEqual("NOT_CONFIGURED", resume_fact_extractor.MODEL_STATUS)


class ResumeFactExtractorQualityTest(unittest.TestCase):
    """E.5-D 质量强化用例：误提取控制与边界样本（人工合成文本）。"""

    def _extract(self, text: str) -> list[resume_fact_extractor.ResumeFactCandidate]:
        return resume_fact_extractor.extract(text)

    def _facts(self, text: str) -> list[str]:
        return [candidate.fact_text for candidate in self._extract(text)]

    # ------------------------------------------------------------------
    # 章节识别
    # ------------------------------------------------------------------

    def test_heading_line_itself_is_never_a_fact(self) -> None:
        facts = self._facts("工作经历：\n某公司 开发工程师\n")
        self.assertNotIn("工作经历", facts)
        self.assertNotIn("工作经历：", facts)

    def test_numbered_headings_are_recognized(self) -> None:
        facts = self._facts("一、工作经历：\n某公司 开发工程师\n2. 项目经历：\n订单系统开发\n")
        self.assertIn("某公司 开发工程师", facts)
        self.assertIn("订单系统开发", facts)
        self.assertNotIn("一、工作经历", facts)

    def test_self_evaluation_section_is_ignored(self) -> None:
        facts = self._facts("自我评价：\n学习能力强，抗压性好，精通沟通\n专业技能：\n熟悉 Java\n")
        self.assertNotIn("学习能力强，抗压性好，精通沟通", facts)
        self.assertIn("熟悉 Java", facts)

    def test_objective_section_is_ignored(self) -> None:
        facts = self._facts("求职意向：\n期望职位：Java 高级开发\n工作经历：\n某公司 工程师\n")
        self.assertNotIn("期望职位：Java 高级开发", facts)

    def test_empty_section_yields_nothing(self) -> None:
        self.assertEqual([], self._extract("专业技能：\n\n工作经历：\n\n"))

    def test_title_only_document_yields_nothing(self) -> None:
        self.assertEqual([], self._extract("张三的简历\n"))

    # ------------------------------------------------------------------
    # 技能词边界与语境
    # ------------------------------------------------------------------

    def test_ascii_alias_requires_word_boundary(self) -> None:
        facts = self._facts("曾参与 Google 与 GoPro 的合作项目，负责兼容性测试。")
        self.assertNotIn("go", facts)

    def test_company_title_is_not_skill(self) -> None:
        facts = self._facts("某科技有限公司 后端开发工程师\n负责订单系统。\n")
        skills = [fact for fact in facts]
        self.assertNotIn("spring", skills)
        self.assertNotIn("go", skills)

    def test_negated_skill_statement_is_skipped(self) -> None:
        facts = self._facts("专业技能：\n不熟悉 Java\n熟悉 Spring Boot\n")
        self.assertNotIn("不熟悉 Java", facts)
        # 别名扫描也不得从否定句中摘出 java
        self.assertNotIn("java", facts)
        self.assertIn("熟悉 Spring Boot", facts)

    def test_negated_experience_is_skipped(self) -> None:
        facts = self._facts("工作经历：\n无独立带团队经验，主要做辅助工作\n")
        self.assertNotIn("无独立带团队经验，主要做辅助工作", facts)

    def test_proficiency_words_are_not_upgraded(self) -> None:
        # "了解" 与 "精通" 保持原样逐字输出，不统一升级为"掌握"
        facts = self._facts("专业技能：\n了解 Docker，精通 Kubernetes\n")
        self.assertIn("了解 Docker，精通 Kubernetes", facts)

    # ------------------------------------------------------------------
    # 年限 / 项目周期 / 参与与主导
    # ------------------------------------------------------------------

    def test_project_duration_is_not_work_experience(self) -> None:
        facts = self._facts("项目经历：\n项目周期 6 个月，双人协作\n")
        experience = [
            candidate for candidate in self._extract("项目经历：\n项目周期 6 个月，双人协作\n")
            if candidate.category == "experience"
        ]
        self.assertEqual([], experience)
        # 项目章节内容仍按 project 类别逐字保留
        self.assertIn("项目周期 6 个月，双人协作", facts)

    def test_participation_wording_preserved_verbatim(self) -> None:
        text = "工作经历：\n参与订单系统重构，负责部分模块\n"
        facts = self._facts(text)
        self.assertIn("参与订单系统重构，负责部分模块", facts)
        # 不把"参与"改写成"主导"
        self.assertNotIn("主导订单系统重构", facts)

    # ------------------------------------------------------------------
    # 混排 / 标点 / 超长
    # ------------------------------------------------------------------

    def test_mixed_language_line_is_captured(self) -> None:
        facts = self._facts("专业技能：\n熟悉 Java 与 Spring Boot，了解 K8s\n")
        self.assertIn("熟悉 Java 与 Spring Boot，了解 K8s", facts)

    def test_punctuation_only_lines_are_skipped(self) -> None:
        text = "专业技能：\n———\n****\n熟悉 Redis\n"
        facts = self._facts(text)
        self.assertNotIn("———", facts)
        self.assertNotIn("****", facts)
        self.assertIn("熟悉 Redis", facts)

    def test_blank_lines_do_not_shift_paragraph(self) -> None:
        text = "专业技能：\n\n熟悉 Redis\n"
        candidates = self._extract(text)
        for candidate in candidates:
            self.assertEqual(
                text.count("\n", 0, candidate.start_offset) + 1, candidate.paragraph
            )

    def test_long_text_is_capped(self) -> None:
        lines = ["专业技能："] + [f"技能条目{i}：熟悉工具{i}" for i in range(300)]
        candidates = self._extract("\n".join(lines))
        self.assertLessEqual(len(candidates), resume_fact_extractor._MAX_CANDIDATES)

    def test_every_evidence_is_verbatim_on_edge_samples(self) -> None:
        samples = [
            "一、专业技能：\n不熟悉 Java，熟悉 Spring Boot\n",
            "项目经历：\n项目周期 6 个月，参与开发\n工作经历：\n3 年经验\n",
            "教育经历：\n重庆工程学院 计算机科学与技术（本科）2022.09-2026.06\n",
            "证书：\nCET-6；软考中级\n兴趣爱好：\n徒步、摄影\n",
        ]
        for sample in samples:
            for candidate in self._extract(sample):
                self.assertEqual(
                    candidate.end_offset - candidate.start_offset, len(candidate.evidence_text))
                self.assertEqual(
                    sample[candidate.start_offset:candidate.end_offset], candidate.evidence_text)
                self.assertIsNone(candidate.page)


if __name__ == "__main__":
    unittest.main()
