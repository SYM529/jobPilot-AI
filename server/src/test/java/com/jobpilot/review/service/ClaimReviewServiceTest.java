package com.jobpilot.review.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;
import com.jobpilot.review.repository.InMemoryClaimReviewRepository;

/**
 * 人工复核服务测试（E.20-F）。
 *
 * <p>全部使用内存替身，<b>不连数据库、不启 Spring</b>；
 * 覆盖创建校验、判重、跨用户、提交与历史追加、并发提交、
 * 以及"复核不改变材料与审批"这条硬边界。
 */
class ClaimReviewServiceTest {

    private static final long OWNER = 101L;
    private static final long OTHER = 202L;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC);

    private InMemoryClaimRepository claimRows;
    private ClaimService claimService;
    private InMemoryApplicationRepository applications;
    private InMemoryJobRepository jobs;
    private ApplicationMaterialStore materials;
    private InMemoryClaimReviewRepository reviews;
    private ClaimReviewService service;

    @BeforeEach
    void setUp() {
        claimRows = new InMemoryClaimRepository();
        InMemoryClaimEvidenceRepository evidence = new InMemoryClaimEvidenceRepository();
        claimService = new ClaimService(claimRows, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()), CLOCK);
        applications = new InMemoryApplicationRepository();
        jobs = new InMemoryJobRepository();
        materials = new ApplicationMaterialStore(CLOCK);
        reviews = new InMemoryClaimReviewRepository();
        service = new ClaimReviewService(reviews, applications, materials, claimService, CLOCK);
    }

    // ------------------------------------------------------------------
    // 种子
    // ------------------------------------------------------------------

    private void seedClaim(long userId, String familyId, String claimId, int versionNo, Long supersedesId) {
        String text = "事实 " + claimId;
        claimRows.insert(new ClaimRepository.NewClaim(userId, familyId, claimId, versionNo,
                ClaimType.SKILL, text, ClaimIds.sha256Hex(text), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.VERIFIED, null, supersedesId));
    }

    private long seedJob(long userId, String title) {
        return jobs.insert(new JobRepository.NewJob(userId, "manual", null, "dk-" + title, title,
                "示例科技", "示例科技", "重庆", null, "JD", ClaimIds.sha256Hex("JD" + title),
                JobLifecycleStatus.ACTIVE, null)).id();
    }

    private long seedApplication(long userId, String title) {
        long jobId = seedJob(userId, title);
        return applications.insert(new ApplicationRepository.NewApplication(
                userId, jobId, null, ApplicationStatus.DRAFTED, ApplicationEnums.Source.MANUAL, null)).id();
    }

    private ApplicationVersion seedVersion(long userId, long applicationId, String content) {
        return materials.appendVersion(userId, applicationId, ApplicationVersionKind.RESUME,
                content, ApplicationVersionCause.CREATE, "manual-template-v1");
    }

    private void citeClaim(long userId, long versionId, String claimId) {
        materials.save(userId, versionId, List.of(new GenerationClaimRefRepository.NewRef(
                0, claimId, null, GenerationClaimRefRole.PRIMARY)));
    }

    /** 一套完整可复核的前置数据：事实族 + 申请 + 材料版本 + 引用。 */
    private Fixture seedReviewable(long userId, String suffix) {
        String familyId = "fam-" + suffix;
        String claimId = "clm-" + suffix;
        seedClaim(userId, familyId, claimId, 1, null);
        long applicationId = seedApplication(userId, "职位-" + suffix);
        ApplicationVersion version = seedVersion(userId, applicationId, "材料正文 " + suffix);
        citeClaim(userId, version.id(), claimId);
        return new Fixture(familyId, claimId, applicationId, version);
    }

    private record Fixture(String familyId, String claimId, long applicationId, ApplicationVersion version) {
    }

    // ------------------------------------------------------------------
    // 创建
    // ------------------------------------------------------------------

    @Test
    @DisplayName("创建：绑定具体材料版本与事实版本，初始为 pending，revision=0")
    void createBindsExactVersions() {
        Fixture fixture = seedReviewable(OWNER, "a");

        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        assertThat(task.status()).isEqualTo(ClaimReviewStatus.PENDING);
        assertThat(task.revision()).isZero();
        assertThat(task.claimFamilyId()).isEqualTo(fixture.familyId());
        assertThat(task.claimId()).isEqualTo(fixture.claimId());
        assertThat(task.claimVersionNo()).isEqualTo(1);
        assertThat(task.applicationId()).isEqualTo(fixture.applicationId());
        assertThat(task.applicationVersionId()).isEqualTo(fixture.version().id());
        assertThat(task.materialVersionNo()).isEqualTo(fixture.version().versionNo());
        assertThat(task.reviewedAt()).isNull();
    }

    @Test
    @DisplayName("创建：同一材料版本 + 同一事实族重复发起 → 40912")
    void createDuplicateOpenRejected() {
        Fixture fixture = seedReviewable(OWNER, "b");
        ClaimReviewService.CreateCommand command = new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id());
        service.create(OWNER, command);

        assertThatThrownBy(() -> service.create(OWNER, command))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_REVIEW_ALREADY_OPEN);
    }

    @Test
    @DisplayName("创建：给出结论后可再次发起新一轮复核")
    void createNewRoundAfterSubmission() {
        Fixture fixture = seedReviewable(OWNER, "c");
        ClaimReviewService.CreateCommand command = new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id());
        ClaimReviewTask first = service.create(OWNER, command);
        service.submit(OWNER, first.id(), ClaimReviewStatus.REVIEWED, "看过了");

        ClaimReviewTask second = service.create(OWNER, command);
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.status()).isEqualTo(ClaimReviewStatus.PENDING);
    }

    @Test
    @DisplayName("创建：跨用户申请 → 40409（不泄露存在性）")
    void createCrossUserApplicationRejected() {
        Fixture fixture = seedReviewable(OWNER, "d");
        seedClaim(OTHER, fixture.familyId(), fixture.claimId(), 1, null);

        assertThatThrownBy(() -> service.create(OTHER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id())))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND);
    }

    @Test
    @DisplayName("创建：claimId 不属于声明的族 → 40001")
    void createClaimFamilyMismatchRejected() {
        Fixture fixture = seedReviewable(OWNER, "e");

        assertThatThrownBy(() -> service.create(OWNER, new ClaimReviewService.CreateCommand(
                "fam-other", fixture.claimId(), fixture.applicationId(), fixture.version().id())))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_ARGUMENT);
    }

    @Test
    @DisplayName("创建：事实不存在 → 40407")
    void createUnknownClaimRejected() {
        Fixture fixture = seedReviewable(OWNER, "f");

        assertThatThrownBy(() -> service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), "clm-not-exist", fixture.applicationId(), fixture.version().id())))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND);
    }

    @Test
    @DisplayName("创建：材料版本不属于该申请 → 40410")
    void createVersionOfOtherApplicationRejected() {
        Fixture fixture = seedReviewable(OWNER, "g");
        long otherApplicationId = seedApplication(OWNER, "另一个职位");
        ApplicationVersion otherVersion = seedVersion(OWNER, otherApplicationId, "另一个正文");

        assertThatThrownBy(() -> service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), otherVersion.id())))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.APPLICATION_VERSION_NOT_FOUND);
    }

    @Test
    @DisplayName("创建：该材料版本并未引用这条事实版本 → 40001（影响关系必须真实）")
    void createWhenVersionDoesNotCiteClaimRejected() {
        Fixture fixture = seedReviewable(OWNER, "h");
        long applicationId = seedApplication(OWNER, "无引用职位");
        ApplicationVersion version = seedVersion(OWNER, applicationId, "没有引用的正文");

        assertThatThrownBy(() -> service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), applicationId, version.id())))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_ARGUMENT);
    }

    // ------------------------------------------------------------------
    // 提交与历史
    // ------------------------------------------------------------------

    @Test
    @DisplayName("提交 reviewed：状态更新、revision=1、追加一条记录")
    void submitReviewed() {
        Fixture fixture = seedReviewable(OWNER, "i");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        ClaimReviewService.TaskDetail detail = service.submit(OWNER, task.id(),
                ClaimReviewStatus.REVIEWED, "  已核对，无需改动  ");

        assertThat(detail.task().status()).isEqualTo(ClaimReviewStatus.REVIEWED);
        assertThat(detail.task().revision()).isEqualTo(1);
        assertThat(detail.task().note()).isEqualTo("已核对，无需改动");
        assertThat(detail.task().reviewedBy()).isEqualTo(OWNER);
        assertThat(detail.task().reviewedAt()).isNotNull();
        assertThat(detail.records()).hasSize(1);
        // E.20-F-S 场景 1：首次成功提交 → record.revision = 1
        assertThat(detail.records().get(0).revision()).isEqualTo(1);
    }

    @Test
    @DisplayName("提交 needs_update：只代表人工判断，不产生任何材料变更")
    void submitNeedsUpdate() {
        Fixture fixture = seedReviewable(OWNER, "j");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        ClaimReviewService.TaskDetail detail = service.submit(OWNER, task.id(),
                ClaimReviewStatus.NEEDS_UPDATE, "材料里写的是旧表述");

        assertThat(detail.task().status()).isEqualTo(ClaimReviewStatus.NEEDS_UPDATE);
        assertThat(detail.records()).hasSize(1);
    }

    @Test
    @DisplayName("重复提交：追加历史而非覆盖，先后两条都保留")
    void repeatedSubmitAppendsHistory() {
        Fixture fixture = seedReviewable(OWNER, "k");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        service.submit(OWNER, task.id(), ClaimReviewStatus.NEEDS_UPDATE, "需要改");
        ClaimReviewService.TaskDetail second = service.submit(OWNER, task.id(),
                ClaimReviewStatus.REVIEWED, "已重新生成过，看过了");

        assertThat(second.task().status()).isEqualTo(ClaimReviewStatus.REVIEWED);
        assertThat(second.task().revision()).isEqualTo(2);
        assertThat(second.records()).hasSize(2);
        assertThat(second.records().get(0).status()).isEqualTo(ClaimReviewStatus.NEEDS_UPDATE);
        assertThat(second.records().get(0).note()).isEqualTo("需要改");
        assertThat(second.records().get(1).status()).isEqualTo(ClaimReviewStatus.REVIEWED);
        // E.20-F-S 场景 7：needs_update 后再次提交 → 历史保留、revision 严格递增 1,2
        assertThat(second.records().get(0).revision()).isEqualTo(1);
        assertThat(second.records().get(1).revision()).isEqualTo(2);
    }

    @Test
    @DisplayName("提交 pending：不是合法结论 → 40001")
    void submitPendingRejected() {
        Fixture fixture = seedReviewable(OWNER, "l");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        assertThatThrownBy(() -> service.submit(OWNER, task.id(), ClaimReviewStatus.PENDING, "x"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_ARGUMENT);
    }

    @Test
    @DisplayName("提交：说明超过 1000 字 → 40001（不写半个记录）")
    void submitNoteTooLongRejected() {
        Fixture fixture = seedReviewable(OWNER, "m");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        assertThatThrownBy(() -> service.submit(OWNER, task.id(), ClaimReviewStatus.REVIEWED,
                "x".repeat(ClaimReviewTask.MAX_NOTE_LENGTH + 1)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_ARGUMENT);
        assertThat(service.detail(OWNER, task.id()).records()).isEmpty();
    }

    @Test
    @DisplayName("提交：跨用户 → 40412")
    void submitCrossUserRejected() {
        Fixture fixture = seedReviewable(OWNER, "n");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        assertThatThrownBy(() -> service.submit(OTHER, task.id(), ClaimReviewStatus.REVIEWED, null))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_REVIEW_NOT_FOUND);
        assertThatThrownBy(() -> service.detail(OTHER, task.id()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_REVIEW_NOT_FOUND);
    }

    @Test
    @DisplayName("并发提交：全部成功或明确冲突，记录数与 revision 始终一致（不丢历史）")
    void concurrentSubmitKeepsHistoryConsistent() throws Exception {
        Fixture fixture = seedReviewable(OWNER, "o");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                Callable<Boolean> job = () -> {
                    gate.await(10, TimeUnit.SECONDS);
                    try {
                        service.submit(OWNER, task.id(), ClaimReviewStatus.REVIEWED, "并发提交");
                        return true;
                    } catch (BusinessException ex) {
                        return false;
                    }
                };
                futures.add(pool.submit(job));
            }
            gate.countDown();
            int succeeded = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(20, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            ClaimReviewService.TaskDetail detail = service.detail(OWNER, task.id());
            assertThat(succeeded).isGreaterThanOrEqualTo(1);
            assertThat(detail.records()).hasSize(succeeded);
            assertThat(detail.task().revision()).isEqualTo(succeeded);
            // E.20-F-S 场景 4：并发冲突重试后 revision 严格唯一且连续（1..succeeded，无重复）
            List<Integer> revisions = detail.records().stream()
                    .map(ClaimReviewRecord::revision)
                    .sorted()
                    .toList();
            assertThat(revisions).isEqualTo(java.util.stream.IntStream
                    .rangeClosed(1, succeeded).boxed().toList());
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // 硬边界：复核不改变材料与审批
    // ------------------------------------------------------------------

    @Test
    @DisplayName("硬边界：提交复核后材料正文、content_hash、版本数都不变")
    void reviewDoesNotTouchMaterial() {
        Fixture fixture = seedReviewable(OWNER, "p");
        ApplicationVersion before = materials.findVersion(OWNER, fixture.applicationId(), fixture.version().id());
        int versionsBefore = materials.findVersions(OWNER, fixture.applicationId()).size();

        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));
        service.submit(OWNER, task.id(), ClaimReviewStatus.NEEDS_UPDATE, "材料需要更新");

        ApplicationVersion after = materials.findVersion(OWNER, fixture.applicationId(), fixture.version().id());
        assertThat(after.content()).isEqualTo(before.content());
        assertThat(after.contentHash()).isEqualTo(before.contentHash());
        assertThat(materials.findVersions(OWNER, fixture.applicationId())).hasSize(versionsBefore);
    }

    // ------------------------------------------------------------------
    // 列表与计数
    // ------------------------------------------------------------------

    @Test
    @DisplayName("列表：按状态过滤、分页与总数正确；跨用户不可见")
    void listFiltersByStatusAndTenant() {
        Fixture first = seedReviewable(OWNER, "q");
        ClaimReviewTask pendingTask = service.create(OWNER, new ClaimReviewService.CreateCommand(
                first.familyId(), first.claimId(), first.applicationId(), first.version().id()));
        Fixture second = seedReviewable(OWNER, "r");
        ClaimReviewTask reviewedTask = service.create(OWNER, new ClaimReviewService.CreateCommand(
                second.familyId(), second.claimId(), second.applicationId(), second.version().id()));
        service.submit(OWNER, reviewedTask.id(), ClaimReviewStatus.REVIEWED, "看过");

        ClaimReviewService.Page all = service.list(OWNER, null, 1, 10);
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.items()).hasSize(2);

        ClaimReviewService.Page onlyPending = service.list(OWNER, ClaimReviewStatus.PENDING, 1, 10);
        assertThat(onlyPending.total()).isEqualTo(1);
        assertThat(onlyPending.items().get(0).id()).isEqualTo(pendingTask.id());

        assertThat(service.list(OTHER, null, 1, 10).total()).isZero();

        ClaimReviewService.FamilyReviewCounts counts = service.countsForFamily(OWNER, first.familyId());
        assertThat(counts.pending()).isEqualTo(1);
        assertThat(counts.reviewed()).isZero();
        assertThat(counts.needsUpdate()).isZero();
    }

    @Test
    @DisplayName("历史记录：findRecords 只返回本任务、本用户的记录，顺序为提交先后")
    void recordsAreScopedAndOrdered() {
        Fixture fixture = seedReviewable(OWNER, "s");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));
        service.submit(OWNER, task.id(), ClaimReviewStatus.NEEDS_UPDATE, "一");
        service.submit(OWNER, task.id(), ClaimReviewStatus.REVIEWED, "二");

        List<ClaimReviewRecord> records = reviews.findRecords(OWNER, task.id());
        assertThat(records).hasSize(2);
        assertThat(records.get(0).note()).isEqualTo("一");
        assertThat(records.get(1).note()).isEqualTo("二");
        assertThat(reviews.findRecords(OTHER, task.id())).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.20-F-S：revision 数据流与原子边界（新增场景）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("场景 2/10：连续提交 revision=1,2,3，历史与任务一一对应")
    void consecutiveSubmitsProduceStrictlyIncreasingRevisions() {
        Fixture fixture = seedReviewable(OWNER, "t1");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        ClaimReviewService.TaskDetail first = service.submit(
                OWNER, task.id(), ClaimReviewStatus.NEEDS_UPDATE, "一");
        ClaimReviewService.TaskDetail second = service.submit(
                OWNER, task.id(), ClaimReviewStatus.REVIEWED, "二");
        ClaimReviewService.TaskDetail third = service.submit(
                OWNER, task.id(), ClaimReviewStatus.REVIEWED, "三");

        assertThat(first.task().revision()).isEqualTo(1);
        assertThat(second.task().revision()).isEqualTo(2);
        assertThat(third.task().revision()).isEqualTo(3);
        assertThat(third.records()).extracting(ClaimReviewRecord::revision)
                .containsExactly(1, 2, 3);
        // E.20-H-R 检查项 A：familyLatestVersionNo 来自服务端 currentOfFamily（单版本族=1）
        assertThat(first.familyLatestVersionNo()).isEqualTo(1);
        assertThat(third.familyLatestVersionNo()).isEqualTo(1);
        // 每条记录的 revision 都等于提交后任务的 revision（场景 10）
        assertThat(third.records().get(0).status()).isEqualTo(ClaimReviewStatus.NEEDS_UPDATE);
    }

    @Test
    @DisplayName("场景 8：用户主动再次提交相同结论 → 允许产生新 revision 与新历史（追加语义）")
    void sameConclusionResubmitAllowed() {
        Fixture fixture = seedReviewable(OWNER, "t2");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        service.submit(OWNER, task.id(), ClaimReviewStatus.REVIEWED, "看过了");
        ClaimReviewService.TaskDetail second = service.submit(
                OWNER, task.id(), ClaimReviewStatus.REVIEWED, "看过了");

        assertThat(second.task().status()).isEqualTo(ClaimReviewStatus.REVIEWED);
        assertThat(second.task().revision()).isEqualTo(2);
        assertThat(second.records()).hasSize(2);
        assertThat(second.records().get(0).revision()).isEqualTo(1);
        assertThat(second.records().get(1).revision()).isEqualTo(2);
        assertThat(second.records().get(1).note()).isEqualTo("看过了");
    }

    @Test
    @DisplayName("场景 3（仓储级）：两个并发请求使用同一旧 revision → 只允许一个成功")
    void repositoryOnlyOneConcurrentSubmitWithSameOldRevisionWins() throws Exception {
        Fixture fixture = seedReviewable(OWNER, "t3");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                Callable<Boolean> job = () -> {
                    gate.await(10, TimeUnit.SECONDS);
                    Instant now = CLOCK.instant();
                    // 所有人都用同一个旧 revision=0 构造提交——只允许一个赢
                    ClaimReviewTask updated = task.withSubmission(
                            ClaimReviewStatus.REVIEWED, "并发", OWNER, now);
                    return reviews.submit(updated, 0,
                            new ClaimReviewRecord(0, task.id(), OWNER,
                                    ClaimReviewStatus.REVIEWED, 1, "并发", OWNER, now)).isPresent();
                };
                futures.add(pool.submit(job));
            }
            gate.countDown();
            int succeeded = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(20, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
            assertThat(reviews.findRecords(OWNER, task.id()))
                    .hasSize(1)
                    .allSatisfy(record -> assertThat(record.revision()).isEqualTo(1));
            assertThat(reviews.findByIdAndUserId(task.id(), OWNER)
                    .orElseThrow().revision()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("场景 5（仓储级）：任务更新失败（revision 冲突）→ 不留下任何历史记录")
    void repositoryFailedUpdateLeavesNoRecord() {
        Fixture fixture = seedReviewable(OWNER, "t4");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));
        service.submit(OWNER, task.id(), ClaimReviewStatus.REVIEWED, "第一次");

        Instant now = CLOCK.instant();
        ClaimReviewTask stale = reviews.findByIdAndUserId(task.id(), OWNER).orElseThrow()
                .withSubmission(ClaimReviewStatus.REVIEWED, "过期提交", OWNER, now);
        // 用已经过期的 expectedRevision=0 提交 → 条件更新失败
        assertThat(reviews.submit(stale, 0,
                new ClaimReviewRecord(0, task.id(), OWNER,
                        ClaimReviewStatus.REVIEWED, 2, "过期提交", OWNER, now))).isEmpty();

        assertThat(reviews.findRecords(OWNER, task.id())).hasSize(1);
        assertThat(reviews.findByIdAndUserId(task.id(), OWNER)
                .orElseThrow().revision()).isEqualTo(1);
    }

    @Test
    @DisplayName("场景 6（仓储级）：历史追加失败（非法记录）→ 不留下已推进的任务 revision")
    void repositoryFailingAppendLeavesTaskUnchanged() {
        Fixture fixture = seedReviewable(OWNER, "t5");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));

        Instant now = CLOCK.instant();
        ClaimReviewTask updated = task.withSubmission(
                ClaimReviewStatus.REVIEWED, "x", OWNER, now);
        // 非法记录（PENDING 不是结论）→ 构造在校验后、任务更新前抛出，任务原状保留
        assertThatThrownBy(() -> reviews.submit(updated, 0,
                new ClaimReviewRecord(0, task.id(), OWNER,
                        ClaimReviewStatus.PENDING, 1, "x", OWNER, now)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(reviews.findByIdAndUserId(task.id(), OWNER)
                .orElseThrow().revision()).isZero();
        assertThat(reviews.findRecords(OWNER, task.id())).isEmpty();
    }

    @Test
    @DisplayName("场景 9（仓储级）：非法 revision 被拒绝（0/负数、与 expectedRevision 不匹配）")
    void repositoryRejectsIllegalRevisionValues() {
        Fixture fixture = seedReviewable(OWNER, "t6");
        ClaimReviewTask task = service.create(OWNER, new ClaimReviewService.CreateCommand(
                fixture.familyId(), fixture.claimId(), fixture.applicationId(), fixture.version().id()));
        Instant now = CLOCK.instant();

        // revision=0 / 负数：领域构造器直接拒绝
        assertThatThrownBy(() -> new ClaimReviewRecord(0, task.id(), OWNER,
                ClaimReviewStatus.REVIEWED, 0, "x", OWNER, now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClaimReviewRecord(0, task.id(), OWNER,
                ClaimReviewStatus.REVIEWED, -3, "x", OWNER, now))
                .isInstanceOf(IllegalArgumentException.class);

        // record.revision 与 expectedRevision+1 不匹配：仓储拒绝，任务原状
        ClaimReviewTask updated = task.withSubmission(
                ClaimReviewStatus.REVIEWED, "x", OWNER, now);
        assertThatThrownBy(() -> reviews.submit(updated, 0,
                new ClaimReviewRecord(0, task.id(), OWNER,
                        ClaimReviewStatus.REVIEWED, 5, "x", OWNER, now)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(reviews.findByIdAndUserId(task.id(), OWNER)
                .orElseThrow().revision()).isZero();
        assertThat(reviews.findRecords(OWNER, task.id())).isEmpty();
    }
}
