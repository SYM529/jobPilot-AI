package com.jobpilot.match.fact;

import java.util.HashMap;
import java.util.Map;

/**
 * 证据来源的**测试替身**（E.4-A）。
 *
 * <p>只用于服务/HTTP 层测试：把"某用户某版本"映射到一段简历文本，
 * 并可按需模拟"简历不存在/版本不存在/文本为空"。
 * 真实归属校验由 {@link TextResumeEvidenceSource} + 数据库负责（BLOCKED 的 JDBC 测试）。
 */
public class InMemoryResumeEvidenceSource implements ResumeEvidenceSource {

    private final Map<String, String> texts = new HashMap<>();

    private final Map<String, Integer> versionNos = new HashMap<>();

    /** 已登记的 (userId, resumeId, versionId) 组合。 */
    public void seed(long userId, long resumeId, long resumeVersionId, int versionNo, String text) {
        String key = key(userId, resumeId, resumeVersionId);
        texts.put(key, text);
        versionNos.put(key, versionNo);
    }

    @Override
    public ResumeEvidenceBundle load(long userId, long resumeId, long resumeVersionId) {
        String key = key(userId, resumeId, resumeVersionId);
        if (!texts.containsKey(key)) {
            // 与生产实现一致：无法区分"不存在"与"不属于你"，统一按不存在处理
            throw new EvidenceSourceException("resume_version_not_found", "简历版本不存在或不属于该简历");
        }
        String text = texts.get(key);
        if (text == null || text.isBlank()) {
            throw new EvidenceSourceException("resume_version_empty", "该简历版本没有可匹配的文本");
        }
        return ResumeEvidenceBundle.of(resumeId, resumeVersionId, versionNos.get(key), text);
    }

    /** 只登记简历（不登记版本），用于模拟"简历存在但版本不属于它"。 */
    public void seedResumeOnly(long userId, long resumeId) {
        texts.put("resume:" + userId + ":" + resumeId, "");
    }

    private static String key(long userId, long resumeId, long resumeVersionId) {
        return userId + ":" + resumeId + ":" + resumeVersionId;
    }

    /** 测试辅助：清空（消除用例间状态耦合）。 */
    public void clear() {
        texts.clear();
        versionNos.clear();
    }
}
