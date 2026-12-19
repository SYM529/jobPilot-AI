package com.jobpilot.resume.parse;

import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 解析能力未启用时的端口实现（{@code app.ai.enabled=false}，或测试装配）。
 *
 * <p>行为：<b>如实失败</b>（{@code extractor_disabled}），绝不返回空成功——
 * 上传仍可完成（原件已保存），用户在页面上看到"解析失败"而不是虚假的空白内容。
 */
public class DisabledResumeTextExtractor implements ResumeTextExtractor {

    @Override
    public ExtractionResult extract(long userId, byte[] content, ResumeFileType type) {
        return ExtractionResult.failure("extractor_disabled");
    }
}
