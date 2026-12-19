package com.jobpilot.job.web;

import java.util.List;

import com.jobpilot.job.service.RemoteOkJobSourceService;

/**
 * 公开职位源（P1-6，RemoteOK）DTO。
 *
 * <p>列表只下发摘要与粗排分（不含 JD 全文）；导入请求只带不透明的
 * {@code candidateId}，JD 全文由服务端缓存/回查得到，避免客户端拼装正文。
 */
public final class JobSourceDtos {

    private JobSourceDtos() {
    }

    /** 候选职位（粗排分不是正式匹配分）。 */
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

        public static Candidate from(RemoteOkJobSourceService.Candidate candidate) {
            return new Candidate(
                    candidate.candidateId(), candidate.sourceJobId(), candidate.title(),
                    candidate.company(), candidate.location(), candidate.salaryText(),
                    candidate.tags(), candidate.postedAt(), candidate.sourceUrl(),
                    candidate.excerpt(), candidate.matchedKeywords(), candidate.roughScore());
        }
    }

    /** 搜索结果（含粗排声明 notice）。 */
    public record SearchResult(
            String source,
            List<String> keywords,
            int fetchedCount,
            int returnedCount,
            List<Candidate> candidates,
            String notice) {

        public static SearchResult from(RemoteOkJobSourceService.SearchResult result) {
            return new SearchResult(
                    result.source(), result.keywords(), result.fetchedCount(),
                    result.returnedCount(),
                    result.candidates().stream().map(Candidate::from).toList(),
                    result.notice());
        }
    }

    /** 导入请求：只带搜索返回的 candidateId（不信任客户端提交的正文）。 */
    public record ImportRequest(String candidateId) {
    }
}
