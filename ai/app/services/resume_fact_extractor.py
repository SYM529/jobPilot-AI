"""简历事实候选抽取（E.5-C 建立基线；E.5-D 质量强化 → rules-resume-2）。

**能力声明（必须如实理解，不得对外宣传为大模型能力）**：

- 这是**确定性的规则抽取器**，不是大模型语义理解；
  真实模型能力状态为 ``NOT_CONFIGURED``——在未获得外部模型服务商、
  模型 API 密钥与数据出境授权之前，本服务不调用任何外部模型，
  也不把简历正文发送到任何未批准的外部服务。
- 输入：已解析的简历纯文本；输出：候选事实（类别 + 事实文本 + 原文证据 + 偏移 + 段落）。
- **不编造**：所有候选的证据都是原文逐字片段（偏移按构造即正确），
  事实文本要么取自原文行、要么是内置词表的规范形式；不猜测工作年限数字、
  项目规模、业绩数字或技术熟练程度。

**E.5-D 质量强化（相对 rules-resume-1）**：

1. ASCII 技能别名按**词边界**匹配：``google`` 不再命中 ``go``、``GoPro`` 不再命中；
2. **否定表述跳过**：「不熟悉 Java」「无 3 年经验」这类行不产出正面事实候选——
   宁可漏掉，也不让否定句以"含关键词"的方式混进匹配；
3. **主观/意向章节忽略**：自我评价、求职意向、兴趣爱好等章节不产出候选
   （主观描述不适合作为可核验事实）；
4. **编号标题归一**：``一、工作经历`` ``2. 项目经历`` 也能正确识别为标题而非事实；
5. **跨章节去重**：技能别名扫描跳过已被章节行候选覆盖的原文区间，
   同一处出现不重复产出两条候选；
6. 年限经验句式维持双条件（``数字+年`` 且含 ``经验``），项目周期/团队规模
   不会被当成工作年限；证据逐字保留「参与/主导」等原文措辞，不升级、不改写。

`page` 恒为 ``None``：纯文本没有页边界，不编造页码；
段落序号按换行切分，**从 1 开始**（E.9-R1：第一段为 1），与 Spring 侧 locator 契约一致。
调用方（Spring Boot）仍会做独立逐字校验；本模块不享受"校验豁免"。
"""

from __future__ import annotations

import re
from dataclasses import dataclass

#: 提取器版本：写入说明与测试断言，便于追溯"这条候选由哪个版本产生"。
EXTRACTOR_VERSION = "rules-resume-2"

#: 真实模型接入状态：未获得授权前恒为 NOT_CONFIGURED（接口契约字段）。
MODEL_STATUS = "NOT_CONFIGURED"

#: 最多输出候选条数（防病态输入撑爆响应；容量上限，非业务承诺）。
_MAX_CANDIDATES = 100

#: 单行最短字符数（过短的行不成候选，如单个词"技能"）。
_MIN_LINE_CHARS = 4

#: 单行最长字符数（超出截断为不候选，避免把整段当一行）。
_MAX_LINE_CHARS = 2000

# ---------------------------------------------------------------------------
# 章节识别（标题行 → 事实类别）
# ---------------------------------------------------------------------------

_SECTION_HEADINGS: dict[str, tuple[str, ...]] = {
    "skill": (
        "专业技能", "技能特长", "技能清单", "专业技能与证书", "技能",
        "technical skills", "skills", "it skills",
    ),
    "experience": (
        "工作经历", "工作经验", "实习经历", "实习经验", "职业经历", "工作履历",
        "work experience", "experience", "employment history",
    ),
    "project": (
        "项目经历", "项目经验", "项目实践",
        "projects", "project experience",
    ),
    "education": (
        "教育经历", "教育背景", "学历教育",
        "education", "academic background",
    ),
    "achievement": (
        "项目成果", "荣誉奖项", "获奖情况", "荣誉", "成果", "成就",
        "achievements", "awards", "honors",
    ),
    "certification": (
        "资格证书", "专业资质", "资质证书", "职业资格", "证书",
        "certifications", "certificates", "licenses",
    ),
    # 主观/意向章节：不产出候选（自我评价是主观描述，不适合作为可核验事实）
    "_ignore": (
        "自我评价", "自我介绍", "个人评价", "自我描述", "个人优势",
        "求职意向", "兴趣爱好", "个人爱好", "关于我",
        "about me", "self evaluation", "objective", "hobbies",
    ),
}

#: 标题行长度上限（超出视为正文而不是标题）。
_HEADING_MAX_CHARS = 24

#: 编号标题前缀：``一、`` ``2.`` ``（三）`` 等（归一后参与标题匹配）。
_NUMBERING_PREFIX = re.compile(r"^(?:[（(]?[一二三四五六七八九十\d]{1,3}[)）]?[、.．:：]|第[一二三四五六七八九十\d]{1,3}[章节部分])\s*")

# ---------------------------------------------------------------------------
# 技能词表（alias -> 规范形式；只判定"文中是否出现"，不推断熟练程度）
# ---------------------------------------------------------------------------

_SKILL_ALIASES: dict[str, str] = {
    "java": "java", "python": "python", "golang": "go", "go": "go",
    "c++": "c++", "c#": "c#", "javascript": "javascript", "typescript": "typescript",
    "php": "php", "rust": "rust", "kotlin": "kotlin", "scala": "scala", "sql": "sql",
    "spring boot": "spring boot", "springboot": "spring boot", "spring cloud": "spring cloud",
    "spring": "spring", "mybatis": "mybatis", "hibernate": "hibernate",
    "vue": "vue", "react": "react", "angular": "angular", "node.js": "node.js",
    "nodejs": "node.js", "django": "django", "flask": "flask", "fastapi": "fastapi",
    "kafka": "kafka", "rabbitmq": "rabbitmq", "rocketmq": "rocketmq",
    "mysql": "mysql", "postgresql": "postgresql", "postgres": "postgresql",
    "redis": "redis", "mongodb": "mongodb", "elasticsearch": "elasticsearch",
    "docker": "docker", "kubernetes": "kubernetes", "k8s": "kubernetes",
    "linux": "linux", "nginx": "nginx", "git": "git", "jenkins": "jenkins",
    "jvm": "jvm", "nlp": "nlp", "llm": "llm", "pytorch": "pytorch", "tensorflow": "tensorflow",
    "微服务": "微服务", "分布式": "分布式", "高并发": "高并发", "高可用": "高可用",
    "消息队列": "消息队列", "缓存": "缓存", "多线程": "多线程", "性能优化": "性能优化",
}

#: ASCII 别名的词边界模板：前后不得是字母/数字（``google`` 不命中 ``go``）。
_ASCII_BOUNDARY = r"(?<![A-Za-z0-9]){pattern}(?![A-Za-z0-9])"

#: 否定表述：含此类模式的行/命中不产出正面技能或年限候选（宁可漏不可错）。
_NEGATION_PATTERNS = (
    re.compile(r"不[熟悉了解掌握会]"),
    re.compile(r"(?:无|没有|缺少|尚无|暂无)[^。；\n]{0,8}经验"),
    re.compile(r"未[掌握接触使用过]"),
    re.compile(r"(?:正在|计划|希望|期待)[^。；\n]{0,8}(?:学习|掌握|了解)"),
)

#: 年限经验句式：数字 + 年 + 经验（整句作为证据，不推断、不换算）。
_YEARS_PATTERN = re.compile(r"\d+\s*年")

#: 联系信息（不作为事实候选）。
_EMAIL_PATTERN = re.compile(r"\S+@\S+\.\S+")
_PHONE_PATTERN = re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)")

#: 行首项目符号（连同后随空白一起从证据中剔除；剔除后仍是原文连续子串）。
_BULLET_CHARS = "-•*·‣◦"


@dataclass(frozen=True)
class ResumeFactCandidate:
    """单条候选事实（证据必须是原文逐字片段）。"""

    category: str
    fact_text: str
    evidence_text: str
    start_offset: int
    end_offset: int
    # 段落序号 1-based（E.9-R1，第一段 = 1）；None = 无法确定段落（E.9-R2）
    paragraph: int | None
    page: int | None


def _normalize_heading(line: str) -> str:
    """标题归一：去编号前缀、首尾空白与常见标点，ASCII 转小写。"""
    stripped = line.strip()
    stripped = _NUMBERING_PREFIX.sub("", stripped)
    stripped = stripped.strip("：:、|｜【】[] ")
    return stripped.lower()


def _is_heading(line: str) -> tuple[bool, str | None]:
    """是否是章节标题行；返回（是否标题，类别）。

    ``_ignore`` 类别表示"是标题但该章节不产出候选"。
    """
    if len(line) > _HEADING_MAX_CHARS:
        return False, None
    normalized = _normalize_heading(line)
    if not normalized:
        return False, None
    for category, headings in _SECTION_HEADINGS.items():
        for heading in headings:
            if normalized == heading:
                return True, category
    return False, None


def _clean_evidence(line: str) -> str | None:
    """从原始行提取候选文本（去首尾空白与行首项目符号），仍是原文连续子串。"""
    stripped = line.strip()
    if not stripped:
        return None
    lead = len(stripped) - len(stripped.lstrip(_BULLET_CHARS + " \t"))
    cleaned = stripped[lead:].rstrip()
    if len(cleaned) < _MIN_LINE_CHARS or len(cleaned) > _MAX_LINE_CHARS:
        return None
    return cleaned


def _is_negated(text: str) -> bool:
    """否定表述判定（整行级）：命中任一否定模式即不产出正面候选。"""
    return any(pattern.search(text) for pattern in _NEGATION_PATTERNS)


def _is_contact_line(text: str) -> bool:
    """联系信息行不构成事实候选。"""
    return bool(_EMAIL_PATTERN.search(text)) or bool(_PHONE_PATTERN.search(text))


def _find_alias_occurrence(text: str, alias: str) -> tuple[int, int] | None:
    """按词边界查找别名首次出现（ASCII 用词边界，中文用子串）。返回 (start, end)。"""
    if alias.isascii():
        lowered = text.lower()
        match = re.search(
            _ASCII_BOUNDARY.format(pattern=re.escape(alias.lower())), lowered)
        if match is None:
            return None
        return match.start(), match.end()
    index = text.find(alias)
    if index < 0:
        return None
    return index, index + len(alias)


def _overlaps(start: int, end: int, ranges: list[tuple[int, int]]) -> bool:
    """该区间是否与任一已接受区间重叠（跨章节去重）。"""
    return any(start < r_end and r_start < end for r_start, r_end in ranges)


def extract(text: str) -> list[ResumeFactCandidate]:
    """抽取候选事实：章节行候选 + 全文技能词扫描，按出现位置排序去重。

    保证：每条候选的 ``evidence_text`` 都是 ``text`` 的逐字子串，
    ``end_offset - start_offset == len(evidence_text)``。
    """
    if not text:
        return []

    candidates: list[ResumeFactCandidate] = []
    seen_fact_keys: set[tuple[str, str]] = set()
    accepted_ranges: list[tuple[int, int]] = []

    def add(candidate: ResumeFactCandidate) -> bool:
        """尝试加入候选；重复（同类别同事实）返回 False 且不加入。"""
        key = (candidate.category, candidate.fact_text.casefold())
        if key in seen_fact_keys:
            return False
        if len(candidates) >= _MAX_CANDIDATES:
            return False
        seen_fact_keys.add(key)
        accepted_ranges.append((candidate.start_offset, candidate.end_offset))
        candidates.append(candidate)
        return True

    # ① 逐行扫描：章节行候选（paragraph 即行号，按换行切分，**1 开始**——E.9-R1；
    #    每行——含标题行与被跳过的行——都必须递增，保证与全文偏移推导一致）
    offset = 0
    paragraph = 1
    current_section: str | None = None
    for line in text.split("\n"):
        line_start = offset
        offset += len(line) + 1  # +1 = 换行符
        try:
            heading, category = _is_heading(line)
            if heading:
                # ``_ignore`` 之外按类别切章；``_ignore`` 章节内不产出候选
                current_section = None if category == "_ignore" else category
                continue
            cleaned = _clean_evidence(line)
            if cleaned is None:
                continue
            if _is_contact_line(cleaned):
                continue
            if _is_negated(cleaned):
                # 否定表述不产出正面事实候选（E.5-D）
                continue
            lead = len(line.strip()) - len(line.strip().lstrip(_BULLET_CHARS + " \t"))
            start = line_start + (len(line) - len(line.lstrip())) + lead
            end = start + len(cleaned)
            if current_section is not None:
                add(ResumeFactCandidate(
                    category=current_section,
                    fact_text=cleaned,
                    evidence_text=cleaned,
                    start_offset=start,
                    end_offset=end,
                    paragraph=paragraph,
                    page=None,
                ))
            # ② 年限经验句式（任何章节）：整句逐字候选，不推断数字；
            #    项目周期（无"经验"字样）不会命中，团队成果不改写归属
            if _YEARS_PATTERN.search(cleaned) and "经验" in cleaned:
                add(ResumeFactCandidate(
                    category="experience",
                    fact_text=cleaned,
                    evidence_text=cleaned,
                    start_offset=start,
                    end_offset=end,
                    paragraph=paragraph,
                    page=None,
                ))
        finally:
            paragraph += 1

    # ③ 全文技能词扫描（词表出现即候选；事实文本=规范形式，证据=原文匹配片段）。
    #    E.5-D：词边界匹配 + 跳过已被章节行候选覆盖的区间（跨章节去重） +
    #    否定语境跳过（"不熟悉 Java" 不产出 java 候选）
    for alias in sorted(_SKILL_ALIASES, key=len, reverse=True):
        occurrence = _find_alias_occurrence(text, alias)
        if occurrence is None:
            continue
        start, end = occurrence
        if _overlaps(start, end, accepted_ranges):
            continue
        window_start = max(0, start - 8)
        if _is_negated(text[window_start:end]):
            continue
        add(ResumeFactCandidate(
            category="skill",
            fact_text=_SKILL_ALIASES[alias],
            evidence_text=text[start:end],
            start_offset=start,
            end_offset=end,
            # 全文技能扫描：段落序号 = 起始偏移之前的换行符个数 + 1（1-based，E.9-R1）
            paragraph=text.count("\n", 0, start) + 1,
            page=None,
        ))

    candidates.sort(key=lambda item: item.start_offset)
    return candidates
