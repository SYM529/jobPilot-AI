package com.jobpilot.job.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.domain.ProvenanceSourceType;
import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.repository.JdbcUserRepository;

/**
 * 职位仓储真实数据库集成测试（E.3-B）。
 *
 * <p><b>BLOCKED 声明</b>：本阶段禁止连接 MySQL / 执行迁移；`V7/V8` 仅生成。
 * DB 可用且迁移执行后原样运行。<b>不以 Mock 冒充数据库约束验证。</b>
 */
class JdbcJobRepositoryTest {

    private static volatile boolean dbAvailable = false;

    private JdbcTemplate jdbc;

    private JdbcJobRepository jobs;

    private JdbcJobProvenanceRepository provenance;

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
        assumeTrue(dbAvailable, "BLOCKED：MySQL 不可达（V7/V8 迁移未执行）");
        jdbc = new JdbcTemplate(newDataSource());
        jobs = new JdbcJobRepository(jdbc);
        provenance = new JdbcJobProvenanceRepository(jdbc);
        users = new JdbcUserRepository(jdbc);
    }

    private static javax.sql.DataSource newDataSource() {
        return TestDatabases.dataSource();
    }

    private long newUser() {
        return users.insert("e3b-it-" + UUID.randomUUID() + "@example.com", "职位集成测试",
                "$argon2id$v=19$m=19456,t=2,p=1$it$hash").id();
    }

    private Job insertJob(long userId, String title) {
        return jobs.insert(new JobRepository.NewJob(
                userId, "manual", null, "d".repeat(60) + UUID.randomUUID().toString().substring(0, 4),
                title, "某公司", "某公司", "重庆", null, "JD", null,
                JobLifecycleStatus.ACTIVE, null));
    }

    @Test
    @DisplayName("新增 + 回读：字段往返、first_seen/last_seen/created_at/updated_at 由数据库写入")
    void insertAndFind() {
        long userId = newUser();
        Job saved = insertJob(userId, "后端工程师");

        assertThat(saved.id()).isPositive();
        assertThat(saved.createdAt()).isNotNull();
        assertThat(saved.updatedAt()).isNotNull();
        Job loaded = jobs.findByIdAndUserId(saved.id(), userId).orElseThrow();
        assertThat(loaded.title()).isEqualTo("后端工程师");
        assertThat(loaded.lifecycleStatus()).isEqualTo(JobLifecycleStatus.ACTIVE);
    }

    @Test
    @DisplayName("隔离：user_id 条件绑定——他人 id 查不到、列表为空")
    void isolation() {
        long owner = newUser();
        long other = newUser();
        Job saved = insertJob(owner, "职位");

        assertThat(jobs.findByIdAndUserId(saved.id(), other)).isEmpty();
        assertThat(jobs.findByUserId(other, new JobRepository.Query(null, 1, 20, "created_at", false, null))
                .items()).isEmpty();
        assertThat(jobs.findByUserId(owner, new JobRepository.Query(null, 1, 20, "created_at", false, null))
                .total()).isEqualTo(1);
    }

    @Test
    @DisplayName("列表：status 过滤 + 分页 + 排序（title）")
    void listFilterAndSort() {
        long userId = newUser();
        insertJob(userId, "B 职位");
        insertJob(userId, "A 职位");
        Job closed = insertJob(userId, "C 职位");
        jobs.updateStatus(userId, closed.id(), JobLifecycleStatus.CLOSED);

        assertThat(jobs.findByUserId(userId,
                new JobRepository.Query(null, 1, 2, "title", true, null)).items())
                .extracting(Job::title).containsExactly("A 职位", "B 职位");
        assertThat(jobs.findByUserId(userId,
                new JobRepository.Query(JobLifecycleStatus.CLOSED, 1, 20, "created_at", false, null))
                .total()).isEqualTo(1);
    }

    @Test
    @DisplayName("更新：内容替换 + 状态更新；updated_at 自动刷新、created_at 不变")
    void updateContentAndStatus() throws Exception {
        long userId = newUser();
        Job saved = insertJob(userId, "旧职位");
        Thread.sleep(1100);

        jobs.updateContent(userId, saved.id(), new JobRepository.ContentUpdate(
                "新职位", "某公司", "某公司", saved.dedupeKey(), "成都", null, "新 JD", null,
                "manual", null));
        jobs.updateStatus(userId, saved.id(), JobLifecycleStatus.CLOSED);

        Job reloaded = jobs.findByIdAndUserId(saved.id(), userId).orElseThrow();
        assertThat(reloaded.title()).isEqualTo("新职位");
        assertThat(reloaded.location()).isEqualTo("成都");
        assertThat(reloaded.lifecycleStatus()).isEqualTo(JobLifecycleStatus.CLOSED);
        assertThat(reloaded.updatedAt()).isAfter(saved.updatedAt());
        assertThat(reloaded.createdAt()).isEqualTo(saved.createdAt());
    }

    @Test
    @DisplayName("provenance：写入/当前查询/置历史/版本号；uk_current 保证同字段仅一条 current")
    void provenanceLifecycle() {
        long userId = newUser();
        Job job = insertJob(userId, "职位");

        provenance.insert(userId, job.id(), "title", "职位", ProvenanceSourceType.USER_EDIT,
                "manual", 1, true);
        assertThat(provenance.nextVersionNo(userId, job.id(), "title")).isEqualTo(2);

        provenance.deactivateCurrent(userId, job.id(), "title");
        provenance.insert(userId, job.id(), "title", "新职位", ProvenanceSourceType.USER_EDIT,
                "manual", 2, true);

        assertThat(provenance.findCurrentByJob(userId, job.id()))
                .extracting(row -> row.fieldName() + ":" + row.versionNo())
                .containsExactly("title:2");
        assertThat(provenance.findCurrentByJobAndField(userId, job.id(), "title")
                .orElseThrow().fieldValueText()).isEqualTo("新职位");
    }

    @Test
    @DisplayName("唯一键：同用户同 dedupe_key 二次插入 → DuplicateKeyException")
    void duplicateDedupeKey() {
        long userId = newUser();
        Job first = insertJob(userId, "职位");

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DuplicateKeyException.class,
                () -> jobs.insert(new JobRepository.NewJob(
                        userId, "manual", null, first.dedupeKey(), "职位", "某公司", "某公司",
                        null, null, "JD", null, JobLifecycleStatus.ACTIVE, null)));
    }
}
