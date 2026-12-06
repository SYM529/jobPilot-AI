package com.jobpilot.resume.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 简历模块配置（E.3-A）。
 *
 * <p><b>默认值即最安全/最保守值</b>，无需修改 {@code application.yml}
 * （本阶段禁止写配置文件/密钥）：
 * <ul>
 *   <li>{@code storage-root} 默认 {@code var/resumes}（工作目录下相对路径）——
 *       <b>不在</b> Web 静态资源目录内；</li>
 *   <li>{@code max-file-size-bytes} 默认 <b>10 MiB</b>：冻结设计<b>未规定</b>简历大小上限，
 *       该值是本期候选（已登记在 E.3-A 报告，等待用户裁决；可通过配置覆盖）。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "app.resume")
public class ResumeProperties {

    /** 存储根目录（本地文件系统实现的根；相对路径按工作目录解析）。 */
    private String storageRoot = "var/resumes";

    /** 单个简历文件最大字节数（默认 10 MiB，候选值见类注释）。 */
    private long maxFileSizeBytes = 10L * 1024 * 1024;

    /** 单次上传请求的最大字节数（略大于文件上限，留给 multipart 边界开销）。 */
    private long maxRequestSizeBytes = 11L * 1024 * 1024;

    /** 人工编辑文本的最大长度（字符；无上游依据，本期候选 200_000）。 */
    private int maxEditedTextChars = 200_000;

    public String getStorageRoot() {
        return storageRoot;
    }

    public void setStorageRoot(String storageRoot) {
        this.storageRoot = storageRoot;
    }

    public long getMaxFileSizeBytes() {
        return maxFileSizeBytes;
    }

    public void setMaxFileSizeBytes(long maxFileSizeBytes) {
        this.maxFileSizeBytes = maxFileSizeBytes;
    }

    public long getMaxRequestSizeBytes() {
        return maxRequestSizeBytes;
    }

    public void setMaxRequestSizeBytes(long maxRequestSizeBytes) {
        this.maxRequestSizeBytes = maxRequestSizeBytes;
    }

    public int getMaxEditedTextChars() {
        return maxEditedTextChars;
    }

    public void setMaxEditedTextChars(int maxEditedTextChars) {
        this.maxEditedTextChars = maxEditedTextChars;
    }
}
