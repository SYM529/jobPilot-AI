package com.jobpilot.application.domain;

/**
 * 申请来源与完成来源（冻结设计 ENUM，不得增删）。
 *
 * <p>依据：phase-d-ddl-spec.md §3.12 —— source 两值、completion_source 两值
 * （MVP 仅 user_reported）。
 */
public final class ApplicationEnums {

    private ApplicationEnums() {
    }

    /** 申请来源。 */
    public enum Source {
        /** 手动创建。 */
        MANUAL("manual"),
        /** 用户自行申报。 */
        USER_REPORTED("user_reported");

        private final String dbValue;

        Source(String dbValue) {
            this.dbValue = dbValue;
        }

        public String dbValue() {
            return dbValue;
        }

        public static Source fromDbValue(String value) {
            for (Source source : values()) {
                if (source.dbValue.equals(value)) {
                    return source;
                }
            }
            throw new IllegalArgumentException("未知的申请来源：" + value);
        }
    }

    /** 完成来源（可空；MVP 仅 user_reported）。 */
    public enum CompletionSource {
        USER_REPORTED("user_reported"),
        PLATFORM_VERIFIED("platform_verified");

        private final String dbValue;

        CompletionSource(String dbValue) {
            this.dbValue = dbValue;
        }

        public String dbValue() {
            return dbValue;
        }

        public static CompletionSource fromDbValue(String value) {
            for (CompletionSource source : values()) {
                if (source.dbValue.equals(value)) {
                    return source;
                }
            }
            throw new IllegalArgumentException("未知的完成来源：" + value);
        }
    }
}
