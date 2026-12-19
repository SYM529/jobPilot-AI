package com.jobpilot.job.web;

import java.util.List;

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobFieldProvenance;

/**
 * 职位相关响应 DTO（E.3-B）。
 *
 * <p>刻意不含 {@code userId} / {@code dedupe_key} / {@code jd_text_hash} /
 * {@code raw_payload} 等内部字段；provenance 只暴露"来源元数据"，不重复下发字段值
 * （JD 全文已在 detail 的 jdText 中）。
 */
public final class JobDtos {

    private JobDtos() {
    }

    /** 列表项。 */
    public record Summary(
            long id,
            String title,
            String company,
            String location,
            String lifecycleStatus,
            String createdAt,
            String updatedAt) {

        public static Summary from(Job job) {
            return new Summary(
                    job.id(), job.title(), job.company(), job.location(),
                    job.lifecycleStatus().dbValue(),
                    job.createdAt().toString(), job.updatedAt().toString());
        }
    }

    /** 字段来源元数据。 */
    public record ProvenanceItem(
            String field,
            String sourceType,
            String sourceRef,
            int versionNo,
            String changedAt) {

        public static ProvenanceItem from(JobFieldProvenance row) {
            return new ProvenanceItem(
                    row.fieldName(), row.sourceType().dbValue(), row.sourceRef(),
                    row.versionNo(), row.changedAt().toString());
        }
    }

    /** 详情（含原始 JD 与当前字段来源）。 */
    public record Detail(
            long id,
            String title,
            String company,
            String location,
            String salaryText,
            String jdText,
            String sourcePlatform,
            String sourceUrl,
            String lifecycleStatus,
            String firstSeen,
            String lastSeen,
            String createdAt,
            String updatedAt,
            List<ProvenanceItem> provenance) {

        public static Detail from(Job job, List<JobFieldProvenance> provenance) {
            return new Detail(
                    job.id(), job.title(), job.company(), job.location(), job.salaryText(),
                    job.jdText(), job.sourcePlatform(), job.sourceUrl(),
                    job.lifecycleStatus().dbValue(),
                    job.firstSeen().toString(), job.lastSeen().toString(),
                    job.createdAt().toString(), job.updatedAt().toString(),
                    provenance.stream().map(ProvenanceItem::from).toList());
        }
    }

    /** 分页包络（api-convention §6：items/page/pageSize/total/totalPages）。 */
    public record Page(
            List<Summary> items,
            int page,
            int pageSize,
            long total,
            int totalPages) {
    }

    /** JD 文件提取结果（只返回文本与类型；不创建职位、不保存原件）。 */
    public record JdExtraction(String text, String fileType) {

        public static JdExtraction from(
                com.jobpilot.job.service.JdExtractionService.JdText result) {
            return new JdExtraction(result.text(), result.fileType());
        }
    }

    /** JD 链接导入请求（只接受 http/https；服务端抓取并提取正文文本）。 */
    public record JdUrlRequest(String url) {
    }

    /** JD 链接导入结果（只返回文本与来源；不创建职位、不保存原网页）。 */
    public record JdUrlImport(String text, String sourceUrl, boolean truncated) {

        public static JdUrlImport from(
                com.jobpilot.job.service.JdUrlImportService.ImportedText result) {
            return new JdUrlImport(result.text(), result.sourceUrl(), result.truncated());
        }
    }
}
