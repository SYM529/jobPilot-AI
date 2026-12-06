package com.jobpilot.health;

/**
 * 后端进程自身的存活快照（E.2-A1）。
 *
 * <p><b>不含</b>数据库、AI 服务、Docker 等外部依赖状态 —— 那些若要用，必须由各自
 * 的就绪检查如实反映，不得在此虚报。
 *
 * @param status  固定为 {@code UP}：能返回本对象即说明进程可处理请求
 * @param service 服务名
 * @param time    采样时刻（UTC ISO-8601，以 {@code Z} 结尾）
 */
public record ServiceHealth(String status, String service, String time) {
}
