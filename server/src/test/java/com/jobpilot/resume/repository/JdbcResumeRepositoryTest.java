package com.jobpilot.resume.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.repository.JdbcUserRepository;

/**
 * {@link JdbcResumeRepository} / {@link JdbcResumeVersionRepository} 的真实数据库集成测试（E.3-A）。
 *
 * <p><b>BLOCKED 声明</b>：本阶段禁止连接 MySQL / 执行迁移（提示词 §七）；
 * 且 {@code resumes.parse_status} 取值仍是【待决】Q-09（未生成迁移），
 * 因此这些用例在 DB 可用且迁移获批执行后才有意义。当前必然跳过，
 * <b>不以 Mock 冒充 JDBC 集成测试</b>。
 */
class JdbcResumeRepositoryTest {

    private static volatile boolean dbAvailable = false;

    private JdbcTemplate jdbc;

    private JdbcResumeRepository resumes;

    private JdbcResumeVersionRepository versions;

    private JdbcUserRepository users;

    @BeforeAll
    static void probeDatabase() {
        try (Connection ignored = openConnection()) {
            dbAvailable = true;
        } catch (Exception ex) {
            dbAvailable = false;
        }
    }

    /** 连接目标统一由 {@link TestDatabases} 决定：库名固定 jobpilot_test，不读 DB_NAME（E.7-F-F-C）。 */
    private static Connection openConnection() throws Exception {
        return TestDatabases.openConnection();
    }

    @BeforeEach
    void setUp() {
        assumeTrue(dbAvailable,
                "BLOCKED：MySQL 不可达 + resumes 迁移未批准（parse_status 取值 Q-09 待决）");
        jdbc = new JdbcTemplate(newDataSource());
        resumes = new JdbcResumeRepository(jdbc);
        versions = new JdbcResumeVersionRepository(jdbc, JsonMapper.builder().build());
        users = new JdbcUserRepository(jdbc);
    }

    private static javax.sql.DataSource newDataSource() {
        return TestDatabases.dataSource();
    }

    private long newUser() {
        return users.insert("e3a-it-" + UUID.randomUUID() + "@example.com", "简历集成测试",
                "$argon2id$v=19$m=19456,t=2,p=1$it$hash").id();
    }

    private Resume insertResume(long userId, String sha) {
        return resumes.insert(new ResumeRepository.NewResume(
                userId, "测试简历", "users/" + userId + "/" + UUID.randomUUID() + ".docx",
                ResumeFileType.DOCX, sha, ResumeParseStatus.PENDING));
    }

    @Test
    @DisplayName("insert + findByIdAndUserId：往返一致；created_at 由数据库写入")
    void insertAndFind() {
        long userId = newUser();
        Resume saved = insertResume(userId, "a".repeat(64));

        assertThat(saved.id()).isPositive();
        assertThat(saved.createdAt()).isNotNull();
        Resume loaded = resumes.findByIdAndUserId(saved.id(), userId).orElseThrow();
        assertThat(loaded.title()).isEqualTo("测试简历");
        assertThat(loaded.parseStatus()).isEqualTo(ResumeParseStatus.PENDING);
    }

    @Test
    @DisplayName("隔离：user_id 条件绑定——他人 id 查不到")
    void isolation() {
        long owner = newUser();
        long other = newUser();
        Resume saved = insertResume(owner, "b".repeat(64));

        assertThat(resumes.findByIdAndUserId(saved.id(), other)).isEmpty();
        assertThat(resumes.findByUserId(other)).isEmpty();
        assertThat(resumes.findByUserId(owner)).hasSize(1);
    }

    @Test
    @DisplayName("版本：create 回读、version_no 递增、content_json 文本往返")
    void versionRoundTrip() {
        long userId = newUser();
        Resume resume = insertResume(userId, "c".repeat(64));

        ResumeVersion v1 = versions.create(userId, resume.id(), 1, "第一版文本", ResumeSource.PARSE);
        ResumeVersion v2 = versions.create(userId, resume.id(), 2, "第二版文本", ResumeSource.USER_EDIT);

        assertThat(v1.id()).isNotEqualTo(v2.id());
        assertThat(versions.findByResume(userId, resume.id()))
                .extracting(ResumeVersion::versionNo).containsExactly(1, 2);
        assertThat(versions.findByIdAndResumeAndUser(v1.id(), resume.id(), userId)
                .orElseThrow().content()).isEqualTo("第一版文本");
        assertThat(versions.nextVersionNo(userId, resume.id())).isEqualTo(3);
    }

    @Test
    @DisplayName("U-4 updated_at：INSERT 自动赋值，UPDATE 自动刷新（数据库维护，应用层不传值）")
    void updatedAt_isMaintainedByDatabase() throws Exception {
        long userId = newUser();
        Resume resume = insertResume(userId, "1".repeat(64));
        java.time.Instant afterInsert = jdbc.queryForObject(
                "SELECT updated_at FROM resumes WHERE id = ?", java.sql.Timestamp.class, resume.id())
                .toInstant();
        assertThat(afterInsert).isNotNull();

        Thread.sleep(1100); // DATETIME 精度为秒：等待跨秒再更新
        resumes.updateParseStatus(userId, resume.id(), ResumeParseStatus.SUCCEEDED);
        java.time.Instant afterUpdate = jdbc.queryForObject(
                "SELECT updated_at FROM resumes WHERE id = ?", java.sql.Timestamp.class, resume.id())
                .toInstant();

        assertThat(afterUpdate).isAfter(afterInsert);
        // created_at 不被 UPDATE 改写
        assertThat(jdbc.queryForObject("SELECT created_at FROM resumes WHERE id = ?",
                java.sql.Timestamp.class, resume.id()).toInstant())
                .isEqualTo(resume.createdAt());
    }

    @Test
    @DisplayName("U-2 CHECK：非法 parse_status 被数据库拒绝（以底层 SQLState/3819 为准，不强绑 Spring 包装类型）")
    void parseStatusCheckConstraint() {
        long userId = newUser();

        // 【E.7-F-D】MySQL 对 CHECK 违反返回 error 3819 / SQLState HY000，Connector/J 抛出的是
        // 通用 java.sql.SQLException；Spring 的 SQLExceptionSubclassTranslator 因此把它归入
        // UncategorizedSQLException 而不是 DataIntegrityViolationException。
        // 稳定契约是"底层 SQL 错误码 + 约束名"，绑定特定 Spring 包装类型只会随框架版本误报。
        org.springframework.dao.DataAccessException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.dao.DataAccessException.class,
                        () -> jdbc.update(
                                "INSERT INTO resumes (user_id, title, original_file_key, "
                                        + "file_type, file_sha256, parse_status, created_at) "
                                        + "VALUES (?, 'x', 'users/1/x.pdf', 'pdf', ?, 'parsing', NOW())",
                                userId, "2".repeat(64)));

        java.sql.SQLException sql = findSqlException(ex);
        // 用 JUnit 断言而非 AssertJ：SQLException 同时匹配 assertThat(T) 与 assertThat(Throwable)，会歧义
        org.junit.jupiter.api.Assertions.assertNotNull(sql, "异常链中必须能找到底层 SQLException");
        assertThat(sql.getErrorCode()).as("MySQL CHECK 违反错误码").isEqualTo(3819);
        assertThat(sql.getSQLState()).isEqualTo("HY000");
        assertThat(sql.getMessage()).contains("chk_resumes_parse_status");
    }

    /** 在异常 cause 链中定位底层 {@link java.sql.SQLException}（E.7-F-D）。 */
    private static java.sql.SQLException findSqlException(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql) {
                return sql;
            }
        }
        return null;
    }

    @Test
    @DisplayName("U-3 外键：current_version_id 只能指向本简历的版本（跨简历/跨用户均失败）")
    void currentVersionFk_enforcesOwnership() {
        long owner = newUser();
        long other = newUser();

        Resume resumeA = insertResume(owner, "3".repeat(64));
        Resume resumeB = insertResume(owner, "4".repeat(64));
        ResumeVersion versionOfB = versions.create(owner, resumeB.id(), 1, "B 的版本",
                ResumeSource.PARSE);

        // 指自己的版本：成功
        ResumeVersion versionOfA = versions.create(owner, resumeA.id(), 1, "A 的版本",
                ResumeSource.PARSE);
        resumes.updateCurrentVersion(owner, resumeA.id(), versionOfA.id());
        assertThat(resumes.findByIdAndUserId(resumeA.id(), owner).orElseThrow()
                .currentVersionId()).isEqualTo(versionOfA.id());

        // 指另一份简历的版本：必须失败（复合外键 (user_id, id, current_version_id)）
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> resumes.updateCurrentVersion(owner, resumeA.id(), versionOfB.id())))
                .isNotNull();

        // 指不存在的版本：必须失败
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> resumes.updateCurrentVersion(owner, resumeA.id(), 999_999L)))
                .isNotNull();
    }

    @Test
    @DisplayName("U-3 历史保留：版本不可级联删除——current_version 指向的版本无法被静默丢弃")
    void versionHistory_isPreserved() {
        long userId = newUser();
        Resume resume = insertResume(userId, "5".repeat(64));
        ResumeVersion v1 = versions.create(userId, resume.id(), 1, "第一版", ResumeSource.PARSE);
        ResumeVersion v2 = versions.create(userId, resume.id(), 2, "第二版", ResumeSource.USER_EDIT);
        resumes.updateCurrentVersion(userId, resume.id(), v2.id());

        // 两版本都在（无可删除接口；此处验证未被指针切换覆盖）
        assertThat(versions.findByResume(userId, resume.id())).hasSize(2);
        assertThat(versions.findByIdAndResumeAndUser(v1.id(), resume.id(), userId)).isPresent();
    }

    @Test
    @DisplayName("版本隔离：他人 userId 读不到该版本")
    void versionIsolation() {
        long owner = newUser();
        long other = newUser();
        Resume resume = insertResume(owner, "d".repeat(64));
        ResumeVersion version = versions.create(owner, resume.id(), 1, "文本", ResumeSource.PARSE);

        assertThat(versions.findByIdAndResumeAndUser(version.id(), resume.id(), other)).isEmpty();
        assertThat(versions.findByResume(other, resume.id())).isEmpty();
    }

    @Test
    @DisplayName("唯一键：同用户同 sha256 二次插入 → DuplicateKeyException（并发去重的最终保障）")
    void duplicateSha_isRejectedByUniqueKey() {
        long userId = newUser();
        String sha = "e".repeat(64);
        insertResume(userId, sha);

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DuplicateKeyException.class,
                () -> insertResume(userId, sha));
    }

    @Test
    @DisplayName("state 更新：parse_status 与 current_version_id 只改目标行，且带 user_id 条件")
    void stateUpdates() {
        long userId = newUser();
        Resume resume = insertResume(userId, "f".repeat(64));
        ResumeVersion version = versions.create(userId, resume.id(), 1, "文本", ResumeSource.PARSE);

        resumes.updateParseStatus(userId, resume.id(), ResumeParseStatus.SUCCEEDED);
        resumes.updateCurrentVersion(userId, resume.id(), version.id());

        Resume loaded = resumes.findByIdAndUserId(resume.id(), userId).orElseThrow();
        assertThat(loaded.parseStatus()).isEqualTo(ResumeParseStatus.SUCCEEDED);
        assertThat(loaded.currentVersionId()).isEqualTo(version.id());
        List<Resume> all = resumes.findByUserId(userId);
        assertThat(all).hasSize(1);
    }
}
