package com.jobpilot.match.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import com.jobpilot.match.domain.MatchWeights;

/**
 * 匹配模块配置（E.4-A）。
 *
 * <p>前缀 {@code app.match}。**密钥不写默认值**：{@code internal-secret} 为空时
 * 要求提取器不会被创建，匹配接口返回 503——与 {@code app.auth.jwt} 的 fail-closed 一致。
 *
 * <p>权重默认值即 {@link MatchWeights#mvpDefault()}，可通过配置覆盖；
 * 任何覆盖都应当同时改 {@code weights.version}，否则同版本号会对应不同算法。
 */
@ConfigurationProperties(prefix = "app.match")
public class MatchProperties {

    private final Ai ai = new Ai();

    private final Weights weights = new Weights();

    /**
     * 证据来源（E.4-D）：{@code resume_text} 或 {@code claims}。
     *
     * <p>默认 {@code resume_text}——与 E.4-A/B/C1 的行为完全一致，现有部署不受影响。
     * 切到 {@code claims} 后，证据只来自"用户已确认的事实 + 其逐字原文证据"，
     * 报告里的每条证据都会带 {@code claimId / claimFamilyId / evidenceId}。
     *
     * <p>非法值在<b>绑定阶段</b>就抛异常（启动失败），而不是悄悄回退到文本模式——
     * 回退会让"以为在用事实层"的部署实际使用未确认的原文，属于语义降级。
     */
    private String evidenceSource = EVIDENCE_SOURCE_RESUME_TEXT;

    /** 允许值：简历原文。 */
    public static final String EVIDENCE_SOURCE_RESUME_TEXT = "resume_text";

    /** 允许值：事实层（Claim / Evidence）。 */
    public static final String EVIDENCE_SOURCE_CLAIMS = "claims";

    public Ai getAi() {
        return ai;
    }

    public Weights getWeights() {
        return weights;
    }

    public String getEvidenceSource() {
        return evidenceSource;
    }

    public void setEvidenceSource(String evidenceSource) {
        String value = evidenceSource == null ? EVIDENCE_SOURCE_RESUME_TEXT : evidenceSource.strip();
        if (!EVIDENCE_SOURCE_RESUME_TEXT.equals(value) && !EVIDENCE_SOURCE_CLAIMS.equals(value)) {
            throw new IllegalArgumentException(
                    "app.match.evidence-source 只允许 resume_text 或 claims，收到：" + evidenceSource);
        }
        this.evidenceSource = value;
    }

    /** 是否使用事实层证据。 */
    public boolean isClaimEvidenceEnabled() {
        return EVIDENCE_SOURCE_CLAIMS.equals(evidenceSource);
    }

    /** 内部 AI 服务（FastAPI）连接参数。 */
    public static class Ai {

        /** 基础地址，如 {@code http://localhost:8000}；为空即"未配置"。 */
        private String baseUrl = "";

        /** 内部 HMAC 密钥（由环境变量注入，不入库、不进日志）。 */
        private String internalSecret = "";

        private int connectTimeoutMs = 3_000;

        private int readTimeoutMs = 15_000;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl == null ? "" : baseUrl.strip();
        }

        public String getInternalSecret() {
            return internalSecret;
        }

        public void setInternalSecret(String internalSecret) {
            this.internalSecret = internalSecret == null ? "" : internalSecret.strip();
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        /** 地址与密钥齐备才算"可用"。 */
        public boolean isConfigured() {
            return !baseUrl.isBlank() && !internalSecret.isBlank();
        }
    }

    /** 权重配置（MVP 暂定，见 {@link MatchWeights} 的说明）。 */
    public static class Weights {

        private double skills = 0.35;

        private double experience = 0.20;

        private double education = 0.15;

        private double location = 0.10;

        private double responsibility = 0.10;

        private double evidenceQuality = 0.10;

        private String version = "mvp-1";

        public double getSkills() {
            return skills;
        }

        public void setSkills(double skills) {
            this.skills = skills;
        }

        public double getExperience() {
            return experience;
        }

        public void setExperience(double experience) {
            this.experience = experience;
        }

        public double getEducation() {
            return education;
        }

        public void setEducation(double education) {
            this.education = education;
        }

        public double getLocation() {
            return location;
        }

        public void setLocation(double location) {
            this.location = location;
        }

        public double getResponsibility() {
            return responsibility;
        }

        public void setResponsibility(double responsibility) {
            this.responsibility = responsibility;
        }

        public double getEvidenceQuality() {
            return evidenceQuality;
        }

        public void setEvidenceQuality(double evidenceQuality) {
            this.evidenceQuality = evidenceQuality;
        }

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }

        /**
         * 转成领域对象。
         *
         * @throws IllegalArgumentException 权重之和不为 1（启动即失败，而不是运行期算出怪分数）
         */
        public MatchWeights toDomain() {
            return new MatchWeights(
                    skills, experience, education, location, responsibility, evidenceQuality, version);
        }
    }
}
