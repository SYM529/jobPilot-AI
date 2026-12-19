package com.jobpilot.job.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobFieldProvenance;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.domain.ProvenanceSourceType;
import com.jobpilot.job.repository.InMemoryJobProvenanceRepository;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;

/**
 * 职位服务测试（E.3-B §八"Service 测试"）。
 *
 * <p>覆盖：新增（含 provenance 初始版本）、列表分页/隔离、详情、编辑（仅变化字段追加
 * provenance 版本、旧 current 置 0）、状态修改、必填校验、去重 409、
 * 数据库失败不返回成功、跨用户 404。
 */
class JobServiceTest {

    private static final long OWNER = 7L;

    private InMemoryJobRepository jobs;

    private InMemoryJobProvenanceRepository provenance;

    private JobService service;

    @BeforeEach
    void setUp() {
        jobs = new InMemoryJobRepository();
        provenance = new InMemoryJobProvenanceRepository();
        service = new JobService(jobs, provenance);
    }

    private JobService.CreateJobCommand command(String title, String company, String jd) {
        return new JobService.CreateJobCommand(
                title, company, "重庆", null, jd, null, null);
    }

    // ------------------------------------------------------------------
    // 新增
    // ------------------------------------------------------------------

    @Test
    @DisplayName("新增：保存全部字段 + provenance 每个用户字段一行（source_type=user_edit, v1, current）")
    void create_persistsJobAndProvenance() {
        JobService.JobDetail detail = service.create(OWNER,
                command("后端工程师", "某公司", "岗位职责：…"));

        Job job = detail.job();
        assertThat(job.id()).isPositive();
        assertThat(job.title()).isEqualTo("后端工程师");
        assertThat(job.lifecycleStatus()).isEqualTo(JobLifecycleStatus.ACTIVE);
        assertThat(job.jdText()).isEqualTo("岗位职责：…");
        assertThat(job.sourcePlatform()).isEqualTo("manual"); // 未填来源时的安全默认
        assertThat(job.companyNormalized()).isEqualTo("某公司");

        List<JobFieldProvenance> rows = detail.provenance();
        assertThat(rows).extracting(JobFieldProvenance::fieldName)
                .contains("title", "company", "location", "jd_text", "lifecycle_status");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.sourceType()).isEqualTo(ProvenanceSourceType.USER_EDIT);
            assertThat(row.versionNo()).isEqualTo(1);
            assertThat(row.current()).isTrue();
            assertThat(row.sourceRef()).isEqualTo("manual");
        });
        // 所有字段都是用户输入：绝不写 platform / ai_inferred
        assertThat(rows).noneMatch(row -> row.sourceType() == ProvenanceSourceType.PLATFORM);
    }

    @Test
    @DisplayName("新增：可空字段为空时不产生虚假值（location 为 null → 不写 location provenance）")
    void create_doesNotFabricateOptionalFields() {
        JobService.JobDetail detail = service.create(OWNER,
                new JobService.CreateJobCommand("职位", "公司", null, null, "JD", null, null));

        assertThat(detail.job().location()).isNull();
        assertThat(detail.job().salaryText()).isNull();
        assertThat(detail.provenance()).extracting(JobFieldProvenance::fieldName)
                .doesNotContain("location", "salary_text");
    }

    @Test
    @DisplayName("新增：必填缺失 → 400 40001（title/company/jdText）")
    void create_requiredFields() {
        for (JobService.CreateJobCommand cmd : new JobService.CreateJobCommand[] {
                command(" ", "公司", "JD"),
                command("职位", null, "JD"),
                command("职位", "公司", "  ")}) {
            assertThatThrownBy(() -> service.create(OWNER, cmd))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                            .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        }
    }

    @Test
    @DisplayName("新增：同用户同公司/职位/地点/JD摘要 → 409 40904（去重键含 jd_text_hash）")
    void create_duplicate_is409() {
        service.create(OWNER, command("后端工程师", "某公司", "JD"));

        // 去重键 = company_normalized | title_normalized | location_normalized | jd_text_hash。
        // 完全相同（含 JD 文本）才判重复 → 409。
        assertThatThrownBy(() -> service.create(OWNER, command("后端工程师", "某公司", "JD")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_ALREADY_EXISTS));
    }

    @Test
    @DisplayName("新增：同一岗位的不同 JD 版本视为不同条目，允许各自保存（去重含 jd_text_hash）")
    void create_differentJdVersion_allowed() {
        service.create(OWNER, command("后端工程师", "某公司", "JD 第一版"));

        // 仅 JD 不同 → 摘要不同 → 不构成重复，正常创建
        JobService.JobDetail second = service.create(
                OWNER, command("后端工程师", "某公司", "JD 第二版"));
        assertThat(second.job().jdText()).isEqualTo("JD 第二版");
        assertThat(jobs.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("新增：另一用户可添加完全相同的职位（去重按 user_id 维度）")
    void create_sameJobDifferentUser_allowed() {
        service.create(OWNER, command("后端工程师", "某公司", "JD"));
        service.create(8L, command("后端工程师", "某公司", "JD"));
        assertThat(jobs.size()).isEqualTo(2);
    }

    // ------------------------------------------------------------------
    // 查询与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("列表：分页 + 只返回当前用户；total/totalPages 正确")
    void list_paginationAndIsolation() {
        for (int i = 0; i < 3; i++) {
            service.create(OWNER, new JobService.CreateJobCommand(
                    "职位" + i, "公司" + i, "重庆", null, "JD" + i, null, null));
        }
        service.create(8L, command("别人的职位", "别公司", "JD"));

        JobService.JobPage page = service.list(OWNER, null, 1, 2, null);
        assertThat(page.items()).hasSize(2);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.totalPages()).isEqualTo(2);
        assertThat(page.items()).allSatisfy(item -> assertThat(item.userId()).isEqualTo(OWNER));

        JobService.JobPage second = service.list(OWNER, null, 2, 2, null);
        assertThat(second.items()).hasSize(1);

        // pageSize 超 100 按 100 处理（约定）
        assertThat(service.list(OWNER, null, 1, 500, null).pageSize()).isEqualTo(100);
    }

    @Test
    @DisplayName("列表：status 过滤与非法 status/sort 拒绝（400）")
    void list_filtersAndSortValidation() {
        service.create(OWNER, command("A", "公司A", "JD"));

        assertThat(service.list(OWNER, "active", 1, 20, "createdAt,asc").items()).hasSize(1);
        assertThat(service.list(OWNER, "closed", 1, 20, null).items()).isEmpty();

        assertThatThrownBy(() -> service.list(OWNER, "archived", 1, 20, null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.list(OWNER, null, 1, 20, "jd_text,desc"))
                .isInstanceOf(BusinessException.class);
    }

    // ------------------------------------------------------------------
    // E.11 / E11-2：关键词检索
    // ------------------------------------------------------------------

    @Test
    @DisplayName("关键词：命中职位名或公司名（大小写不敏感），total 为过滤后真实总数")
    void list_keywordMatchesTitleOrCompany() {
        service.create(OWNER, command("Java 后端工程师", "字节跳动", "JD-A"));
        service.create(OWNER, command("前端工程师", "Java 科技", "JD-B"));
        service.create(OWNER, command("产品经理", "另一家公司", "JD-C"));
        service.create(8L, command("Java 架构师", "别人公司", "JD-D"));

        // 命中 title
        JobService.JobPage byTitle = service.list(OWNER, null, 1, 20, null, "后端");
        assertThat(byTitle.items()).hasSize(1);
        assertThat(byTitle.items().get(0).title()).isEqualTo("Java 后端工程师");

        // 命中 company（第二家的公司名含 Java）
        JobService.JobPage byCompany = service.list(OWNER, null, 1, 20, null, "java");
        assertThat(byCompany.items()).hasSize(2);
        assertThat(byCompany.total()).isEqualTo(2);
        assertThat(byCompany.items()).allSatisfy(job -> assertThat(job.userId()).isEqualTo(OWNER));

        // 无命中 → 空结果 + total=0（不是"全量兜底"）
        JobService.JobPage none = service.list(OWNER, null, 1, 20, null, "不存在的关键词");
        assertThat(none.items()).isEmpty();
        assertThat(none.total()).isZero();
        assertThat(none.totalPages()).isZero();
    }

    @Test
    @DisplayName("关键词：与 status 组合过滤；空白关键词视为不过滤")
    void list_keywordCombinesWithStatusAndBlankIsIgnored() {
        long target = service.create(OWNER, command("Java 后端", "A 公司", "JD")).job().id();
        service.create(OWNER, command("Java 前端", "B 公司", "JD"));
        service.updateStatus(OWNER, target, JobLifecycleStatus.CLOSED);

        JobService.JobPage combined = service.list(OWNER, "closed", 1, 20, null, "Java");
        assertThat(combined.items()).hasSize(1);
        assertThat(combined.items().get(0).id()).isEqualTo(target);

        assertThat(service.list(OWNER, null, 1, 20, null, "   ").total()).isEqualTo(2);
        assertThat(service.list(OWNER, null, 1, 20, null, null).total()).isEqualTo(2);
    }

    @Test
    @DisplayName("关键词：超长直接 400（不把超长串打到数据库）")
    void list_keywordTooLongRejected() {
        service.create(OWNER, command("职位", "公司", "JD"));

        assertThatThrownBy(() -> service.list(OWNER, null, 1, 20, null, "x".repeat(101)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("详情/编辑/状态：他人一律 404 40405（不泄露存在性）")
    void isolation() {
        long jobId = service.create(OWNER, command("职位", "公司", "JD")).job().id();

        assertThatThrownBy(() -> service.detail(8L, jobId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_NOT_FOUND));
        assertThatThrownBy(() -> service.update(8L, jobId, new JobService.UpdateJobCommand(
                "改", "改", null, null, "JD", null, null, null)))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.updateStatus(8L, jobId, JobLifecycleStatus.CLOSED))
                .isInstanceOf(BusinessException.class);

        // 原数据未变
        assertThat(service.detail(OWNER, jobId).job().title()).isEqualTo("职位");
    }

    // ------------------------------------------------------------------
    // 编辑与状态
    // ------------------------------------------------------------------

    @Test
    @DisplayName("编辑：仅变化字段追加 provenance 版本（v2/current），旧行置 is_current=0")
    void update_appendsProvenanceOnlyForChangedFields() {
        JobService.JobDetail created = service.create(OWNER, command("职位", "公司", "旧 JD"));
        long jobId = created.job().id();
        int rowsAfterCreate = provenance.size();

        service.update(OWNER, jobId, new JobService.UpdateJobCommand(
                "职位", "公司", "重庆", null, "新 JD", null, null, null));

        // 只有 jd_text 变化 → 只加一行
        assertThat(provenance.size()).isEqualTo(rowsAfterCreate + 1);
        JobFieldProvenance jdCurrent = provenance.findCurrentByJobAndField(OWNER, jobId, "jd_text")
                .orElseThrow();
        assertThat(jdCurrent.versionNo()).isEqualTo(2);
        assertThat(jdCurrent.fieldValueText()).isEqualTo("新 JD");
        assertThat(jdCurrent.current()).isTrue();

        // 历史行保留且 is_current=0
        List<JobFieldProvenance> history = provenance.all().stream()
                .filter(row -> row.fieldName().equals("jd_text") && !row.current())
                .toList();
        assertThat(history).hasSize(1);
        assertThat(history.get(0).versionNo()).isEqualTo(1);
        assertThat(history.get(0).fieldValueText()).isEqualTo("旧 JD");
    }

    @Test
    @DisplayName("编辑：无变化不写 provenance；清空可空字段也产生新版本（值变化的证据）")
    void update_noChange_noProvenance() {
        JobService.JobDetail created = service.create(OWNER, command("职位", "公司", "JD"));
        long jobId = created.job().id();
        int before = provenance.size();

        service.update(OWNER, jobId, new JobService.UpdateJobCommand(
                "职位", "公司", "重庆", null, "JD", null, null, null));
        assertThat(provenance.size()).isEqualTo(before);

        service.update(OWNER, jobId, new JobService.UpdateJobCommand(
                "职位", "公司", null, null, "JD", null, null, null));
        assertThat(service.detail(OWNER, jobId).job().location()).isNull();
        JobFieldProvenance locationCurrent =
                provenance.findCurrentByJobAndField(OWNER, jobId, "location").orElseThrow();
        assertThat(locationCurrent.versionNo()).isEqualTo(2);
        assertThat(locationCurrent.fieldValueText()).isEmpty();
    }

    @Test
    @DisplayName("状态更新：仅接受三个合法值；写入 lifecycle_status provenance 新版本")
    void updateStatus() {
        long jobId = service.create(OWNER, command("职位", "公司", "JD")).job().id();

        JobService.JobDetail detail = service.updateStatus(OWNER, jobId, JobLifecycleStatus.CLOSED);
        assertThat(detail.job().lifecycleStatus()).isEqualTo(JobLifecycleStatus.CLOSED);
        assertThat(provenance.findCurrentByJobAndField(OWNER, jobId, "lifecycle_status")
                .orElseThrow().fieldValueText()).isEqualTo("closed");

        // 幂等：状态未变不新增版本
        int rows = provenance.size();
        service.updateStatus(OWNER, jobId, JobLifecycleStatus.CLOSED);
        assertThat(provenance.size()).isEqualTo(rows);
    }

    // ------------------------------------------------------------------
    // 故障路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("数据库失败：异常上抛，不返回成功")
    void repositoryFailure_propagates() {
        JobRepository failing = new InMemoryJobRepository() {
            @Override
            public Job insert(NewJob newJob) {
                throw new IllegalStateException("模拟数据库故障");
            }
        };
        JobService broken = new JobService(failing, provenance);

        assertThatThrownBy(() -> broken.create(OWNER, command("职位", "公司", "JD")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("模拟数据库故障");
    }
}
