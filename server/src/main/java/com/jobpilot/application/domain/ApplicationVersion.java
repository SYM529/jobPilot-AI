package com.jobpilot.application.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 申请材料版本（对应 {@code application_versions} 表 / ddl-spec §3.13）。
 *
 * <p><b>持久化状态（如实声明）</b>：表结构由 V16 建立，迁移已执行到 V22。
 * 实现由 {@code app.persistence.mode} 决定：{@code memory} 时由进程内存 Store 承载
 * （重启丢失历史）；{@code jdbc} 时由 JDBC 适配器落库，重启后保留。
 * 本 record 字段与 V16 列一一对应。
 *
 * <p>语义（冻结设计原文）：
 * <ul>
 *   <li>{@code kind}：ENUM('resume','cover','greeting','reply') 四值不得增删；</li>
 *   <li>{@code cause}：ENUM('create','user_edit','refine','regenerate') 四值不得增删
 *       ——<b>业务动作</b>，与 {@code generator}（实现来源）语义独立，详见
 *       {@link ApplicationVersionCause}。<b>注意</b>：语义独立不等于值域互斥——
 *       规格只给 {@code generator VARCHAR(64) NULL}，未禁止其取值与 cause 字面相同；</li>
 *   <li>{@code versionNo}：UQ(application_id, kind, version_no) —— <b>按 kind 独立递增</b>；</li>
 *   <li>{@code contentJson}：第一期承载 {"text": ...}（与 resume_versions 同约定）；</li>
 *   <li>{@code contentHash}：content 的 SHA-256（审批一致性比对唯一真相源，G-T9）；</li>
 *   <li>历史不可变：修改 = 追加新版本，旧版本正文与哈希原样保留。</li>
 * </ul>
 */
public record ApplicationVersion(
        long id,
        long userId,
        long applicationId,
        int versionNo,
        ApplicationVersionKind kind,
        String content,
        String contentHash,
        ApplicationVersionCause cause,
        String generator,
        Instant createdAt) {

    public ApplicationVersion {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        if (userId <= 0 || applicationId <= 0) {
            throw new IllegalArgumentException("userId / applicationId 必须为正整数");
        }
        if (versionNo < 1) {
            throw new IllegalArgumentException("version_no 必须从 1 开始");
        }
        Objects.requireNonNull(kind, "kind 不能为 null");
        Objects.requireNonNull(content, "content 不能为 null");
        if (contentHash == null || !contentHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("content_hash 必须是 64 位小写十六进制");
        }
        Objects.requireNonNull(cause, "cause 不能为 null");
        // generator 只做长度约束（VARCHAR(64)），不设值域互斥——冻结规格未要求
        // （E.7-D1 更正：E.7-D 曾禁止 generator 等于 cause 字面值，属无规格依据的自创约束）。
        // 语义分离靠"两个字段各司其职 + 调用点固定映射"保证，不靠拒绝合法字符串。
        if (generator != null && generator.length() > 64) {
            throw new IllegalArgumentException("generator 长度不得超过 64（VARCHAR(64)）");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }
}
