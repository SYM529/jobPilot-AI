package com.jobpilot.application.domain;

/**
 * 材料版本的产生原因（{@code application_versions.cause}，Q-17 已批准的四值 ENUM，E.7-D）。
 *
 * <p><b>裁决原文（不得增删取值）</b>：
 * {@code ENUM('create','user_edit','refine','regenerate')}。
 *
 * <p><b>语义分工（不可混用）</b>：
 * <ul>
 *   <li>{@code cause} = <b>业务动作</b>——这个版本"因为什么动作"产生；</li>
 *   <li>{@code generator} = <b>实现/来源标识</b>——由哪段代码或哪个模型产出
 *       （如 {@code manual-create}、{@code manual-edit}、
 *       {@code generation:local-template-v1}）。</li>
 * </ul>
 * 不允许把生成器标识写进 {@code cause}，也不允许用 {@code generator} 字符串
 * 替代 {@code cause} 承载业务语义（两者独立，见 {@link ApplicationVersion} 的构造校验）。
 *
 * <p><b>本阶段调用点映射（E.7-D 实现约定）</b>：
 * <pre>
 *   ApplicationService.create        → CREATE      （申请创建时的首个空草稿版本）
 *   ApplicationService.editContent   → USER_EDIT   （用户手工编辑保存）
 *   MaterialGenerationService        → 该 kind 尚无版本 ? CREATE : REGENERATE
 *                                      （生成端点：首次生成 = 创建；已有版本再生成 = 重新生成）
 *   REFINE                           → 预留：当前无调用点（AI 精修流程尚未实现，不虚构使用）
 * </pre>
 *
 * <p>严格解析：未知值抛异常（不接受数据库里出现规格外取值而不报错）。
 */
public enum ApplicationVersionCause {

    /** 创建：申请创建时的首个材料版本（空草稿）。 */
    CREATE("create"),

    /** 用户编辑：用户手工修改并保存为新版本。 */
    USER_EDIT("user_edit"),

    /** 精修：对已有材料的定向润色（当前无调用点，保留取值）。 */
    REFINE("refine"),

    /** 重新生成：已有该类型版本后，由生成端点再次产出。 */
    REGENERATE("regenerate");

    private final String dbValue;

    ApplicationVersionCause(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格解析：未知值抛异常。 */
    public static ApplicationVersionCause fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("cause 不能为 null");
        }
        for (ApplicationVersionCause cause : values()) {
            if (cause.dbValue.equals(value)) {
                return cause;
            }
        }
        throw new IllegalArgumentException("未知的材料版本原因：" + value);
    }
}
