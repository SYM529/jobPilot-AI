package com.jobpilot.job.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 公开职位源接入（P1-6，仅 RemoteOK）。
 *
 * <h2>边界与安全</h2>
 * <ul>
 *   <li><b>只读公开数据源</b>：只请求硬编码的 {@code https://remoteok.com/api}
 *       （域名白名单由构造保证，不接受用户提供 URL），不跟随重定向，超时 10s，
 *       响应体上限 3 MB；失败明确报 503，不返回伪造结果。</li>
 *   <li><b>不自动投递</b>：只做「找 + 粗排 + 导入为职位」，导入后复用既有
 *       {@link JobService#create} 校验/去重/字段来源（provenance）链路；是否匹配、
 *       是否生成材料全部由用户手动发起。</li>
 *   <li><b>粗排口径</b>：列表的 {@code roughScore} 只按关键词命中（标题 +3 / 标签 +3 /
 *       描述 +1）计算，<b>不是正式匹配分</b>；正式评分仍走既有匹配引擎。</li>
 *   <li><b>缓存</b>：解析后的候选（含清洗后的 JD 全文）在内存缓存 5 分钟，
 *       导入时命中缓存；过期则拉全量列表回查（无需用户重新搜索）。</li>
 * </ul>
 *
 * <p>RemoteOK 公开 API 注意：返回数组第 0 项是 legal notice（没有 {@code position}），
 * 解析时跳过；{@code description} 是 HTML，复用 {@link JdUrlImportService#extractText}
 * 清洗为线性纯文本；{@code tags=} 只覆盖其固定标签集（如 {@code spring} 无标签），
 * 因此标签检索为空时回退全量列表在本地按关键词筛选。
 */
public class RemoteOkJobSourceService {

    public static final String SOURCE_PLATFORM = "remoteok";

    /** 硬编码数据源（仅此一个主机；不从请求参数拼 URL）。 */
    static final String FEED_URL = "https://remoteok.com/api";

    static final int MAX_KEYWORDS = 3;
    static final int MAX_KEYWORD_LENGTH = 32;
    static final int MAX_LIMIT = 50;
    static final int MAX_FEED_BYTES = 3 * 1024 * 1024;
    static final int CACHE_TTL_MILLIS = 5 * 60 * 1000;
    static final int CACHE_MAX_ENTRIES = 1000;
    static final int JD_MAX_LENGTH = 200_000;
    static final int FIELD_MAX_LENGTH = 255;
    static final int URL_MAX_LENGTH = 1024;
    static final int EXCERPT_LENGTH = 160;
    static final int MAX_TAGS = 30;

    /** 对外固定声明：列表只是粗排、不是正式匹配分；不自动投递。 */
    static final String NOTICE = "粗排仅按关键词命中（标题/标签/描述）计算，不是正式匹配分；"
            + "导入为职位后请到「职位匹配」发起正式匹配。仅展示与导入，不自动投递。";

    private static final Logger log = LoggerFactory.getLogger(RemoteOkJobSourceService.class);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** 抓取端口（测试可注入固定 JSON；生产实现只打 remoteok.com）。 */
    @FunctionalInterface
    public interface FeedFetcher {
        /** @param tag 标签（已小写）；{@code null} 表示全量列表（导入回查兜底用）。 */
        String fetch(String tag);
    }

    /** 归一后的候选（含清洗后的 JD 全文；仅服务端缓存使用，列表不 bare 下发）。 */
    public record SourceJob(
            String sourceJobId,
            String title,
            String company,
            String location,
            String salaryText,
            List<String> tags,
            String postedAt,
            String sourceUrl,
            String jdText) {
    }

    /** 搜索返回的候选摘要（不含 JD 全文；导入时按 {@code candidateId} 落库）。 */
    public record Candidate(
            String candidateId,
            String sourceJobId,
            String title,
            String company,
            String location,
            String salaryText,
            List<String> tags,
            String postedAt,
            String sourceUrl,
            String excerpt,
            List<String> matchedKeywords,
            int roughScore) {
    }

    /** 搜索结果。 */
    public record SearchResult(
            String source,
            List<String> keywords,
            int fetchedCount,
            int returnedCount,
            List<Candidate> candidates,
            String notice) {
    }

    private record Ranked(SourceJob job, List<String> matchedKeywords, int roughScore) {
    }

    private record CachedJob(SourceJob job, long expiresAtMillis) {
    }

    private final FeedFetcher fetcher;
    private final Clock clock;
    private final JobService jobService;
    private final ConcurrentHashMap<String, CachedJob> cache = new ConcurrentHashMap<>();

    /** 生产装配：真实 HTTP 抓取 RemoteOK 公开 API。 */
    public RemoteOkJobSourceService(JobService jobService) {
        this(new HttpFeedFetcher(), Clock.systemUTC(), jobService);
    }

    /** 测试注入：固定 feed + 时钟。 */
    RemoteOkJobSourceService(FeedFetcher fetcher, Clock clock, JobService jobService) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
        this.jobService = Objects.requireNonNull(jobService, "jobService 不能为 null");
    }

    /**
     * 按关键词搜索 RemoteOK 职位（粗排）。
     *
     * @throws BusinessException 400 关键词非法；503 职位源不可用（不返回伪造结果）
     */
    public SearchResult search(String rawKeywords, int limit) {
        List<String> keywords = parseKeywords(rawKeywords);
        if (limit < 1) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "limit 必须 ≥ 1");
        }
        int cap = Math.min(limit, MAX_LIMIT);
        long now = clock.millis();

        List<SourceJob> fetched = parseFeed(fetcher.fetch(keywords.get(0)));
        if (fetched.isEmpty()) {
            // RemoteOK tags 是固定标签集（如 spring 无标签）：标签为空时回退全量列表本地筛选
            log.info("remoteok tag search empty, fallback to full feed: tag={}", keywords.get(0));
            fetched = parseFeed(fetcher.fetch(null));
        }
        cachePutAll(fetched, now);

        List<Candidate> candidates = rank(fetched, keywords).stream()
                .limit(cap)
                .map(RemoteOkJobSourceService::toCandidate)
                .toList();
        String notice = NOTICE
                + (candidates.isEmpty()
                        ? "未命中任何职位：RemoteOK 以英文标签/描述为主，可换用 java、python、backend、remote 等关键词。"
                        : "");
        return new SearchResult(SOURCE_PLATFORM, keywords, fetched.size(), candidates.size(),
                candidates, notice);
    }

    /**
     * 把候选导入为当前用户的职位（复用 {@link JobService#create}：校验、去重、provenance 全走既有链路）。
     *
     * @throws BusinessException 400 candidateId 为空；404 候选不存在/已下线；409 职位已存在
     */
    public JobService.JobDetail importCandidate(long userId, String rawCandidateId) {
        String candidateId = rawCandidateId == null ? "" : rawCandidateId.trim();
        if (candidateId.isEmpty()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "candidateId 不能为空");
        }
        long now = clock.millis();
        SourceJob job = lookup(candidateId, now);
        if (job == null) {
            // 缓存过期（>5 分钟）：拉全量列表按 id 回查，避免要求用户重新搜索
            List<SourceJob> all = parseFeed(fetcher.fetch(null));
            cachePutAll(all, now);
            job = lookup(candidateId, now);
        }
        if (job == null) {
            throw new BusinessException(ApiErrorCode.NOT_FOUND,
                    "职位源中未找到该职位（可能已下线），请重新搜索");
        }
        return jobService.create(userId, new JobService.CreateJobCommand(
                job.title(), job.company(), job.location(), job.salaryText(), job.jdText(),
                SOURCE_PLATFORM, job.sourceUrl()));
    }

    // ------------------------------------------------------------------ 关键词与粗排

    /** 解析关键词：逗号/空白分隔，小写去重，最多 {@value #MAX_KEYWORDS} 个，单个 ≤ {@value #MAX_KEYWORD_LENGTH}。 */
    static List<String> parseKeywords(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "keywords 不能为空（请输入职位关键词，如 java 或 java,spring）");
        }
        LinkedHashSet<String> distinct = new LinkedHashSet<>();
        for (String part : raw.toLowerCase(Locale.ROOT).split("[,，;；\\s]+")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                distinct.add(trimmed);
            }
        }
        if (distinct.isEmpty()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "keywords 不能为空");
        }
        if (distinct.size() > MAX_KEYWORDS) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "关键词最多 " + MAX_KEYWORDS + " 个（用逗号或空格分隔）");
        }
        for (String keyword : distinct) {
            if (keyword.length() > MAX_KEYWORD_LENGTH) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "单个关键词长度不得超过 " + MAX_KEYWORD_LENGTH + " 字符");
            }
        }
        return List.copyOf(distinct);
    }

    /**
     * 本地粗排：逐关键词检查标题(+3)、标签(+3，标签全等)、描述(+1)；至少命中一个关键词才保留。
     * 分数不是匹配引擎的正式分，仅用于候选排序。
     */
    static List<Ranked> rank(List<SourceJob> jobs, List<String> keywords) {
        List<Ranked> ranked = new ArrayList<>();
        for (SourceJob job : jobs) {
            String title = job.title().toLowerCase(Locale.ROOT);
            String desc = job.jdText().toLowerCase(Locale.ROOT);
            List<String> tags = job.tags().stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();
            int score = 0;
            List<String> matched = new ArrayList<>();
            for (String keyword : keywords) {
                int keywordScore = 0;
                if (title.contains(keyword)) {
                    keywordScore += 3;
                }
                if (tags.stream().anyMatch(tag -> tag.equals(keyword))) {
                    keywordScore += 3;
                }
                if (desc.contains(keyword)) {
                    keywordScore += 1;
                }
                if (keywordScore > 0) {
                    matched.add(keyword);
                    score += keywordScore;
                }
            }
            if (!matched.isEmpty()) {
                ranked.add(new Ranked(job, List.copyOf(matched), score));
            }
        }
        ranked.sort((a, b) -> {
            int byScore = Integer.compare(b.roughScore(), a.roughScore());
            if (byScore != 0) {
                return byScore;
            }
            int byDate = b.job().postedAt().compareTo(a.job().postedAt());
            if (byDate != 0) {
                return byDate;
            }
            return a.job().sourceJobId().compareTo(b.job().sourceJobId());
        });
        return ranked;
    }

    private static Candidate toCandidate(Ranked ranked) {
        SourceJob job = ranked.job();
        String flat = job.jdText().replace('\n', ' ');
        String excerpt = flat.length() <= EXCERPT_LENGTH
                ? flat
                : flat.substring(0, EXCERPT_LENGTH) + "…";
        return new Candidate(
                SOURCE_PLATFORM + ":" + job.sourceJobId(),
                job.sourceJobId(),
                job.title(),
                job.company(),
                job.location(),
                job.salaryText(),
                job.tags(),
                job.postedAt(),
                job.sourceUrl(),
                excerpt,
                ranked.matchedKeywords(),
                ranked.roughScore());
    }

    // ------------------------------------------------------------------ RemoteOK JSON 解析

    /** 解析 RemoteOK 数组响应：跳过 legal notice / 缺字段条目；清洗 HTML 描述为 JD 文本。 */
    static List<SourceJob> parseFeed(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (RuntimeException ex) {
            log.warn("remoteok feed parse failed: {}", ex.getClass().getSimpleName());
            throw sourceUnavailable("职位源（RemoteOK）返回格式异常，请稍后重试");
        }
        if (root == null || !root.isArray()) {
            throw sourceUnavailable("职位源（RemoteOK）返回格式异常，请稍后重试");
        }
        List<SourceJob> jobs = new ArrayList<>();
        for (JsonNode item : root) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String sourceJobId = text(item, "id");
            String title = truncate(text(item, "position"), FIELD_MAX_LENGTH);
            String company = truncate(text(item, "company"), FIELD_MAX_LENGTH);
            String descriptionHtml = text(item, "description");
            // 第 0 项 legal notice 没有 position/description，自然跳过
            if (sourceJobId.isEmpty() || title.isEmpty() || company.isEmpty()
                    || descriptionHtml.isEmpty()) {
                continue;
            }
            String jdText = truncate(stripHtml(descriptionHtml), JD_MAX_LENGTH);
            if (jdText.isEmpty()) {
                continue;
            }
            String url = text(item, "url");
            if (url.isEmpty()) {
                url = text(item, "apply_url");
            }
            if (!url.startsWith("https://") && !url.startsWith("http://")) {
                url = "";
            }
            jobs.add(new SourceJob(
                    truncate(sourceJobId, 64),
                    title,
                    company,
                    nullIfBlank(truncate(text(item, "location"), FIELD_MAX_LENGTH)),
                    nullIfBlank(salaryText(item)),
                    parseTags(item),
                    truncate(text(item, "date"), 64),
                    nullIfBlank(truncate(url, URL_MAX_LENGTH)),
                    jdText));
        }
        return jobs;
    }

    private static String stripHtml(String html) {
        return JdUrlImportService.extractText(html.getBytes(StandardCharsets.UTF_8),
                "https://remoteok.com");
    }

    private static List<String> parseTags(JsonNode item) {
        JsonNode tagsNode = item.get("tags");
        if (tagsNode == null || !tagsNode.isArray()) {
            return List.of();
        }
        List<String> tags = new ArrayList<>();
        for (JsonNode node : tagsNode) {
            String tag = node.asText("").trim().toLowerCase(Locale.ROOT);
            if (!tag.isEmpty() && tag.length() <= 40 && !tags.contains(tag)) {
                tags.add(tag);
                if (tags.size() >= MAX_TAGS) {
                    break;
                }
            }
        }
        return List.copyOf(tags);
    }

    private static String salaryText(JsonNode item) {
        long min = longField(item, "salary_min");
        long max = longField(item, "salary_max");
        if (min <= 0 && max <= 0) {
            return null;
        }
        if (min > 0 && max > 0) {
            return truncate("USD " + min + " - " + max, FIELD_MAX_LENGTH);
        }
        return truncate(min > 0 ? "USD from " + min : "USD up to " + max, FIELD_MAX_LENGTH);
    }

    private static long longField(JsonNode item, String field) {
        JsonNode value = item.get(field);
        if (value == null || value.isNull()) {
            return 0L;
        }
        return value.asLong(0L);
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return "";
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return "";
        }
        return value.asText("").trim();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    // ------------------------------------------------------------------ 缓存

    private void cachePutAll(List<SourceJob> jobs, long now) {
        long expiresAt = now + CACHE_TTL_MILLIS;
        for (SourceJob job : jobs) {
            cache.put(SOURCE_PLATFORM + ":" + job.sourceJobId(), new CachedJob(job, expiresAt));
        }
        if (cache.size() > CACHE_MAX_ENTRIES) {
            cache.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= now);
            if (cache.size() > CACHE_MAX_ENTRIES) {
                cache.clear();
            }
        }
    }

    private SourceJob lookup(String candidateId, long now) {
        CachedJob entry = cache.get(candidateId);
        if (entry == null) {
            return null;
        }
        if (entry.expiresAtMillis() <= now) {
            cache.remove(candidateId, entry);
            return null;
        }
        return entry.job();
    }

    // ------------------------------------------------------------------ 真实 HTTP 抓取

    private static BusinessException sourceUnavailable(String message) {
        return new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, message);
    }

    /** 真实 HTTP 抓取：固定 remoteok.com，不跟随重定向，超时 10s，响应体上限 3 MB。 */
    static final class HttpFeedFetcher implements FeedFetcher {

        private final HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        @Override
        public String fetch(String tag) {
            URI uri = URI.create(FEED_URL + (tag == null
                    ? ""
                    : "?tags=" + URLEncoder.encode(tag, StandardCharsets.UTF_8)));
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "JobPilot/1.0 (job-source: remoteok)")
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            try {
                HttpResponse<InputStream> response = client.send(
                        request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() != 200) {
                    closeQuietly(response.body());
                    throw sourceUnavailable("职位源（RemoteOK）返回异常（HTTP "
                            + response.statusCode() + "），请稍后重试");
                }
                return readUtf8Limited(response.body());
            } catch (BusinessException ex) {
                throw ex;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw sourceUnavailable("职位源（RemoteOK）请求被中断，请稍后重试");
            } catch (IOException ex) {
                log.warn("remoteok fetch failed: {}", ex.getClass().getSimpleName());
                throw sourceUnavailable("职位源（RemoteOK）暂时不可用，请稍后重试");
            }
        }

        private static String readUtf8Limited(InputStream body) {
            try (InputStream in = body) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int total = 0;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_FEED_BYTES) {
                        throw sourceUnavailable("职位源（RemoteOK）返回内容过大，已中止");
                    }
                    out.write(buffer, 0, read);
                }
                return out.toString(StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw sourceUnavailable("职位源（RemoteOK）读取失败，请稍后重试");
            }
        }

        private static void closeQuietly(InputStream in) {
            try {
                in.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }
}
