"""职位要求结构化提取（E.4-A）。

**能力声明（必须如实理解）**：这是**确定性的规则提取器**，不是大模型语义理解。

- 输入：职位描述全文；输出：逐条要求（原文片段 + 归一文本 + 类别 + 必需/优先 + 偏移）。
- 所有输出都带 `raw_text` 与 `start_offset/end_offset`，**指向原文的逐字片段**，
  调用方据此可回溯；提取器不生成原文没有的内容。
- 技能关键词来自内置词表（{@link #_SKILL_ALIASES} 的 Python 版本），
  **只做"文中是否出现"的判定**，不判断熟练程度、不做语义等价推断。
- 无法归类或过短的行标记 `uncertain=True`，**不猜测**其类别。

因为不调用任何模型，结果可复现、可测试；后续接入模型时保持同一输出契约即可替换实现。
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

#: 提取器版本：写入说明与测试断言，便于日后追溯"这条结论由哪个版本产生"。
EXTRACTOR_VERSION = "rules-mvp-1"

#: 单条要求原文上限（超出则截断并标记 uncertain，避免病态长行）。
_MAX_LINE_CHARS = 4000

#: 最多输出要求条数。
_MAX_REQUIREMENTS = 200

# ---------------------------------------------------------------------------
# 章节识别
# ---------------------------------------------------------------------------

_REQUIRED_HEADINGS = (
    "任职要求", "岗位要求", "职位要求", "应聘要求", "资格要求", "任职资格",
    "我们需要你", "requirements", "qualifications", "what you'll need",
)
_PREFERRED_HEADINGS = (
    "加分项", "加分", "优先考虑", "优先条件", "preferred", "nice to have", "bonus",
)
_RESPONSIBILITY_HEADINGS = (
    "岗位职责", "工作职责", "职位描述", "工作内容", "职责描述", "你将会做什么",
    "responsibilities", "what you'll do",
)

_HEADING_MAX_CHARS = 24

# ---------------------------------------------------------------------------
# 技能词表（alias -> 规范形式）
# ---------------------------------------------------------------------------

_SKILL_ALIASES: dict[str, str] = {
    # 语言
    "java": "java", "python": "python", "golang": "go", "go": "go",
    "c++": "c++", "c#": "c#", "javascript": "javascript", "typescript": "typescript",
    "php": "php", "ruby": "ruby", "rust": "rust", "kotlin": "kotlin",
    "scala": "scala", "swift": "swift", "sql": "sql",
    # 框架 / 中间件
    "spring boot": "spring boot", "springboot": "spring boot", "spring cloud": "spring cloud",
    "spring": "spring", "mybatis": "mybatis", "hibernate": "hibernate",
    "vue": "vue", "react": "react", "angular": "angular", "node.js": "node.js",
    "nodejs": "node.js", "django": "django", "flask": "flask", "fastapi": "fastapi",
    "gin": "gin", "express": "express", "netty": "netty",
    "kafka": "kafka", "rabbitmq": "rabbitmq", "rocketmq": "rocketmq", "mq": "消息队列",
    # 数据
    "mysql": "mysql", "postgresql": "postgresql", "postgres": "postgresql",
    "oracle": "oracle", "redis": "redis", "mongodb": "mongodb", "mongo": "mongodb",
    "elasticsearch": "elasticsearch", "es": "elasticsearch", "clickhouse": "clickhouse",
    "hive": "hive", "spark": "spark", "flink": "flink", "hadoop": "hadoop", "tidb": "tidb",
    # 工程 / 运维
    "docker": "docker", "kubernetes": "kubernetes", "k8s": "kubernetes", "linux": "linux",
    "nginx": "nginx", "jenkins": "jenkins", "git": "git", "ci/cd": "ci/cd",
    "terraform": "terraform", "prometheus": "prometheus", "grafana": "grafana",
    "aws": "aws", "azure": "azure", "阿里云": "阿里云",
    # 概念（中文）
    "微服务": "微服务", "分布式": "分布式", "高并发": "高并发", "高可用": "高可用",
    "消息队列": "消息队列", "缓存": "缓存", "多线程": "多线程", "并发编程": "并发编程",
    "jvm": "jvm", "性能优化": "性能优化", "领域驱动": "领域驱动", "ddd": "领域驱动",
    "tdd": "tdd", "敏捷": "敏捷", "单元测试": "单元测试", "代码审查": "代码审查",
    "机器学习": "机器学习", "深度学习": "深度学习", "nlp": "nlp", "llm": "llm",
    "pytorch": "pytorch", "tensorflow": "tensorflow",
    # 通用能力
    "沟通": "沟通", "团队协作": "团队协作", "项目管理": "项目管理", "数据分析": "数据分析",
}

_ASCII_ALIASES = {k: v for k, v in _SKILL_ALIASES.items() if k.isascii()}
_CJK_ALIASES = {k: v for k, v in _SKILL_ALIASES.items() if not k.isascii()}

#: ASCII 别名按长度倒序，保证 "spring boot" 先于 "spring" 命中。
_ASCII_PATTERNS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(rf"(?<![a-z0-9+#.]){re.escape(alias)}(?![a-z0-9+#])"), canonical)
    for alias, canonical in sorted(_ASCII_ALIASES.items(), key=lambda kv: -len(kv[0]))
]

_YEARS_PATTERN = re.compile(
    r"(\d{1,2})\s*(?:\+|年)?\s*(?:及|以)?上?\s*[^0-9\n]{0,12}?经验"
)
_EDUCATION_RANKS: dict[str, int] = {
    "博士": 5, "硕士": 4, "本科": 3, "学士": 3, "大专": 2, "专科": 2, "中专": 1, "高中": 0,
}
_LOCATION_LABELS = ("工作地点", "工作城市", "办公地点", "base地", "base", "地点")
_BULLET_PREFIX = re.compile(r"^\s*(?:[-*•·●○]|\d+[.、)）]|[（(]\d+[)）])\s*")


@dataclass
class Requirement:
    """单条职位要求（输出契约的领域形态）。"""

    requirement_id: str
    category: str
    level: str
    raw_text: str
    normalized_text: str
    keywords: list[str] = field(default_factory=list)
    years_required: int | None = None
    education_level: str | None = None
    start_offset: int = 0
    end_offset: int = 0
    uncertain: bool = False


def _heading_kind(text: str) -> tuple[str, str] | None:
    """识别章节标题 → (kind, level)。仅当整行确实是标题时返回。"""
    if not text or len(text) > _HEADING_MAX_CHARS:
        return None
    stripped = text.rstrip(":：").strip().lower()
    if len(stripped) < 2 or len(stripped) > _HEADING_MAX_CHARS:
        return None
    # 标题行不应携带具体要求内容（如"任职要求：熟悉 Java"是要求而非标题）
    if find_keywords(stripped):
        return None
    for heading in _REQUIRED_HEADINGS:
        if heading in stripped:
            return ("required", "required")
    for heading in _PREFERRED_HEADINGS:
        if heading in stripped:
            return ("preferred", "preferred")
    for heading in _RESPONSIBILITY_HEADINGS:
        if heading in stripped:
            return ("responsibility", "unspecified")
    return None


def find_keywords(text: str) -> list[str]:
    """返回文本中出现的技能规范名（按出现顺序去重）。"""
    lowered = text.lower()
    hits: list[tuple[int, str]] = []
    for pattern, canonical in _ASCII_PATTERNS:
        match = pattern.search(lowered)
        if match:
            hits.append((match.start(), canonical))
    for alias, canonical in _CJK_ALIASES.items():
        position = text.find(alias)
        if position >= 0:
            hits.append((position, canonical))
    ordered: list[str] = []
    for _, canonical in sorted(hits, key=lambda item: item[0]):
        if canonical not in ordered:
            ordered.append(canonical)
    return ordered


def _extract_years(text: str) -> int | None:
    match = _YEARS_PATTERN.search(text)
    if not match:
        return None
    try:
        years = int(match.group(1))
    except (TypeError, ValueError):
        return None
    return years if 0 < years <= 50 else None


def _extract_education(text: str) -> str | None:
    # 取文本中出现的最高学历要求（"本科及以上" ⇒ 本科）
    best: str | None = None
    best_rank = -1
    for keyword, rank in _EDUCATION_RANKS.items():
        if keyword in text and rank > best_rank:
            best, best_rank = keyword, rank
    return best


def _extract_location_keywords(text: str) -> list[str]:
    lowered = text.lower()
    value = text
    for label in _LOCATION_LABELS:
        position = lowered.find(label)
        if position >= 0:
            value = text[position + len(label):]
            break
    tokens = [token.strip() for token in re.split(r"[,，/、;；|\s]+", value)]
    return [token for token in tokens if 2 <= len(token) <= 20][:5]


def extract(jd_text: str) -> list[Requirement]:
    """从职位描述中提取要求列表（确定性、可复现）。"""
    if not jd_text or not jd_text.strip():
        return []

    requirements: list[Requirement] = []
    section = "unspecified"
    counter = 0

    for match in re.finditer(r"[^\n]*", jd_text):
        line = match.group(0)
        if not line.strip():
            continue
        # 逐字偏移：去掉项目符号后，内容真实起点 = 行首 + 前导空白 + 符号长度。
        # 这样 raw_text 才能与 jd_text[start:end] 完全一致（可回溯，不靠模型复述）。
        lstripped = line.lstrip()
        without_bullet = _BULLET_PREFIX.sub("", lstripped)
        content = without_bullet.strip()
        if not content:
            continue
        # 行内前导空白 + 被去掉的项目符号（含符号后的空白）+ 内容前的空白
        leading = (len(line) - len(lstripped)) + (len(lstripped) - len(without_bullet)) + (
            len(without_bullet) - len(without_bullet.lstrip())
        )
        content_offset = match.start() + leading

        heading = _heading_kind(content)
        if heading is not None:
            section = heading[0]
            continue

        truncated = len(content) > _MAX_LINE_CHARS
        raw = content[:_MAX_LINE_CHARS]
        keywords = find_keywords(raw)
        years = _extract_years(raw)
        education = _extract_education(raw) if any(
            token in raw for token in _EDUCATION_RANKS
        ) else None

        if years is not None:
            category = "experience"
        elif education is not None:
            category = "education"
        elif any(label in raw.lower() for label in _LOCATION_LABELS):
            category = "location"
        elif keywords:
            category = "skill"
        elif section == "responsibility":
            category = "responsibility"
        else:
            category = "other"

        if category == "location":
            keywords = _extract_location_keywords(raw)

        if section == "preferred":
            level = "preferred"
        elif category == "responsibility":
            level = "unspecified"
        elif section == "required":
            level = "required"
        else:
            # 无章节标题时：技能/经验/学历/地点行按"必需"处理（JD 正文默认是硬性条件），
            # 但保留 uncertain 标记以便调用方区分"未声明"与"明确必需"。
            level = "required" if category != "other" else "unspecified"

        uncertain = truncated or (category == "other" and not keywords) or len(raw) < 3

        counter += 1
        offset_start = content_offset
        requirements.append(
            Requirement(
                requirement_id=f"req-{counter:03d}",
                category=category,
                level=level,
                raw_text=raw,
                normalized_text=re.sub(r"\s+", " ", raw).strip(),
                keywords=keywords,
                years_required=years,
                education_level=education,
                start_offset=offset_start,
                end_offset=offset_start + len(raw),
                uncertain=uncertain,
            )
        )
        if len(requirements) >= _MAX_REQUIREMENTS:
            break

    return requirements
