package com.jobpilot.resume.parse;

import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 简历文本提取端口（E.3-A §A3）。
 *
 * <p><b>架构归属</b>：冻结架构把「文档解析」明确划给 AI FastAPI 服务
 * （{@code phase-d-system-architecture.md}：「FastAPI | 文档解析、LLM 推理…」，
 * 简历管理依赖「AI解析」；流程为「上传 → 存原件 → AI: T1 解析」）。
 * 因此 Spring 侧<b>不</b>内嵌 PDF/DOCX 解析器，只定义端口并由
 * {@link AiServiceResumeTextExtractor} 调内部 AI 服务实现——
 * 把解析逻辑搬到 Spring 会违反既有架构。
 *
 * <p><b>失败语义</b>：任何失败（不可用/空文本/损坏/加密）都返回
 * {@link ExtractionResult#failure(String)}，<b>绝不</b>返回空成功；
 * 调用方据此写 {@code parse_status=failed}，不生成版本。
 */
public interface ResumeTextExtractor {

    /**
     * @param userId  当前认证用户（内部调用签名覆盖该值，AI 服务据此建立可信身份）
     * @param content 原始字节（调用方已校验过类型一致性）
     * @param type    文件类型
     * @return 成功（含非空文本）或失败（含机器可读原因，不含简历正文）
     */
    ExtractionResult extract(long userId, byte[] content, ResumeFileType type);
}
