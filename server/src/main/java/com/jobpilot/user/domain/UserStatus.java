package com.jobpilot.user.domain;

/**
 * 用户账户状态（E.2-B2）。
 *
 * <p><b>依据</b>：{@code phase-d-database-design.md} §2.1 只写了字段名 {@code status}、
 * <b>未给任何取值</b>（{@code ddl-spec} §3.1 标为【待决】Q-03）；
 * 取值集由 E.2-B1 人工裁决确定为 {@code active} / {@code disabled}。
 *
 * <p><b>刻意不包含的状态（每条都有理由，不是遗漏）</b>：
 * <ul>
 *   <li>{@code deleted} —— 删除态由 {@code users.deleted_at} 表达。若两者并存，
 *       会出现"status=deleted 但 deleted_at 为 null"的双真相，且无法回答
 *       "以哪个为准"；</li>
 *   <li>{@code pending} / {@code unverified} —— 系统<b>没有</b>邮箱验证流程（无发信能力），
 *       引入后用户会卡在一个永远退不出的状态；</li>
 *   <li>{@code locked} —— 无登录实现，锁定策略（失败次数、时长、解锁方式）无从定义。</li>
 * </ul>
 *
 * <p><b>不提供任何状态转换方法</b>（如 {@code disable()}）：转换规则、触发方、审计要求
 * 均未裁决。加了方法就等于凭空规定业务流程，而流程是要被审计的。
 *
 * <p><b>数据库表示</b>：{@code VARCHAR(16)} + {@code CHECK (status IN ('active','disabled'))}，
 * 不带 {@code DEFAULT}——默认值隐藏"谁在什么时候把状态设成了 active"，注册流程显式设置更安全。
 */
public enum UserStatus {

    /** 正常可用。 */
    ACTIVE("active"),

    /** 已停用：不允许登录，但数据保留（与软删除不同，可恢复）。 */
    DISABLED("disabled");

    private final String dbValue;

    UserStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    /** 落库值（{@code users.status} 列的取值）。 */
    public String dbValue() {
        return dbValue;
    }

    /**
     * 由落库值解析状态。
     *
     * <p><b>刻意严格</b>：不做 trim、不做大小写容错、不做别名映射。
     * 理由——库里的值只可能有两种来源：应用写入（必然是本枚举的 {@code dbValue}）
     * 或人工/迁移脚本误写。对后者容错，等于把数据损坏悄悄掩盖成"正常"，
     * 而这类损坏一旦被容错吞掉，就再也不会有人去修。
     *
     * @param value 落库值
     * @return 对应状态
     * @throws IllegalArgumentException 值为 {@code null}、空白或不在取值集内
     */
    public static UserStatus fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("用户状态不能为 null");
        }
        for (UserStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException(
                "未知的用户状态：" + value + "（允许值：active, disabled）");
    }
}
