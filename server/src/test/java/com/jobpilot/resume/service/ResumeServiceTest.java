package com.jobpilot.resume.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.parse.ExtractionResult;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.resume.storage.ResumeStorage;
import com.jobpilot.resume.storage.ResumeStorageException;

/**
 * 简历服务测试（E.3-A §六：领域 + 集成语义，不含数据库）。
 *
 * <p>覆盖：上传成功（建 parse 版本 + 置 succeeded + 更新当前版本）、解析失败（
 * 只置 failed 不建版本）、存储失败（零记录）、数据库失败（清理孤立文件）、
 * 重复文件 409、人工编辑追加新版本（保留原始版本）、跨用户 404、空文本拒绝。
 */
class ResumeServiceTest {

    private InMemoryResumeRepository resumes;

    private InMemoryResumeVersionRepository versions;

    private RecordingStorage storage;

    private StubExtractor extractor;

    private ResumeService service;

    private static final long OWNER = 7L;

    @BeforeEach
    void setUp() {
        resumes = new InMemoryResumeRepository();
        versions = new InMemoryResumeVersionRepository();
        storage = new RecordingStorage();
        extractor = new StubExtractor();
        ResumeProperties properties = new ResumeProperties();
        service = new ResumeService(resumes, versions, storage, extractor,
                new ResumeUploadValidator(properties), properties);
    }

    static byte[] docx() {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return buffer.toByteArray();
    }

    // ------------------------------------------------------------------
    // 上传
    // ------------------------------------------------------------------

    @Test
    @DisplayName("上传成功：原件已存 + 简历 succeeded + 生成 version_no=1 的 parse 版本 + 当前版本指针")
    void upload_success() {
        ResumeService.UploadOutcome outcome =
                service.upload(OWNER, "简历.docx", null, docx());

        assertThat(outcome.resume().parseStatus()).isEqualTo(ResumeParseStatus.SUCCEEDED);
        assertThat(outcome.resume().currentVersionId()).isNotNull();
        assertThat(outcome.version()).isNotNull();
        assertThat(outcome.version().versionNo()).isEqualTo(1);
        assertThat(outcome.version().source()).isEqualTo(ResumeSource.PARSE);
        assertThat(outcome.version().content()).isEqualTo("张三\n后端工程师");
        assertThat(storage.storedKeys).hasSize(1);
        assertThat(resumes.size()).isEqualTo(1);
        assertThat(versions.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("解析失败：简历 failed、不建版本、原件保留（用户可见失败，不是空成功）")
    void upload_parseFailure_marksFailedWithoutVersion() {
        extractor.result = ExtractionResult.failure("empty_text");

        ResumeService.UploadOutcome outcome =
                service.upload(OWNER, "empty.docx", null, docx());

        assertThat(outcome.resume().parseStatus()).isEqualTo(ResumeParseStatus.FAILED);
        assertThat(outcome.version()).isNull();
        assertThat(outcome.resume().currentVersionId()).isNull();
        assertThat(versions.size()).isZero();
        assertThat(storage.storedKeys).hasSize(1); // 原件保留，用户可重新触发解析（本期无重试端点）
    }

    @Test
    @DisplayName("存储失败：零数据库记录（不产生虚假成功）")
    void upload_storageFailure_noRecord() {
        storage.failOnStore = true;

        assertThatThrownBy(() -> service.upload(OWNER, "简历.docx", null, docx()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));

        assertThat(resumes.size()).isZero();
        assertThat(versions.size()).isZero();
    }

    @Test
    @DisplayName("数据库失败：清理刚写入的原件（无孤立文件）")
    void upload_databaseFailure_cleansFile() {
        InMemoryResumeRepository failing = new InMemoryResumeRepository() {
            @Override
            public Resume insert(NewResume newResume) {
                throw new IllegalStateException("模拟数据库故障");
            }
        };
        ResumeProperties properties = new ResumeProperties();
        ResumeService broken = new ResumeService(failing, versions, storage, extractor,
                new ResumeUploadValidator(properties), properties);

        assertThatThrownBy(() -> broken.upload(OWNER, "简历.docx", null, docx()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(storage.storedKeys).hasSize(1);
        assertThat(storage.deletedKeys).containsExactlyElementsOf(storage.storedKeys);
    }

    @Test
    @DisplayName("重复文件（同用户同 SHA）→ 409 40903，不重复建记录、不重复存原件")
    void upload_duplicate_is40903() {
        service.upload(OWNER, "简历.docx", null, docx());

        assertThatThrownBy(() -> service.upload(OWNER, "副本.docx", null, docx()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_ALREADY_EXISTS));

        assertThat(resumes.size()).isEqualTo(1);
        assertThat(storage.storedKeys).hasSize(1);
    }

    @Test
    @DisplayName("隔离：不同用户上传相同文件互不影响（去重按 user_id 维度）")
    void upload_sameFileDifferentUsers_allowed() {
        service.upload(7L, "a.docx", null, docx());
        service.upload(8L, "a.docx", null, docx());

        assertThat(resumes.size()).isEqualTo(2);
        assertThat(service.list(7L)).hasSize(1);
        assertThat(service.list(8L)).hasSize(1);
    }

    // ------------------------------------------------------------------
    // 查询与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("查询隔离：他人不能读到我的简历（404 40403，不泄露存在性）")
    void requireResume_isolation() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());

        assertThatThrownBy(() -> service.requireResume(8L, outcome.resume().id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_NOT_FOUND));
    }

    @Test
    @DisplayName("版本列表：按 version_no 升序；他人访问简历 → 404")
    void listVersions_isolation() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());

        assertThat(service.listVersions(OWNER, outcome.resume().id()))
                .extracting(ResumeVersion::versionNo)
                .containsExactly(1);
        assertThatThrownBy(() -> service.listVersions(8L, outcome.resume().id()))
                .isInstanceOf(BusinessException.class);
    }

    // ------------------------------------------------------------------
    // 人工编辑（新版本，不覆盖）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("人工编辑：追加 version_no=2 / source=user_edit，原始 parse 版本完整保留")
    void edit_appendsNewVersion_keepsOriginal() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());
        long resumeId = outcome.resume().id();
        long baseVersionId = outcome.version().id();

        ResumeVersion edited = service.createEditedVersion(
                OWNER, resumeId, baseVersionId, "  修改后的文本  ");

        assertThat(edited.versionNo()).isEqualTo(2);
        assertThat(edited.source()).isEqualTo(ResumeSource.USER_EDIT);
        assertThat(edited.content()).isEqualTo("修改后的文本");

        List<ResumeVersion> all = service.listVersions(OWNER, resumeId);
        assertThat(all).hasSize(2);
        assertThat(all.get(0).source()).isEqualTo(ResumeSource.PARSE);
        assertThat(all.get(0).content()).isEqualTo("张三\n后端工程师"); // 原始版本未被覆盖
        assertThat(all.get(1).source()).isEqualTo(ResumeSource.USER_EDIT);

        // 当前版本指针指向新版本
        assertThat(service.requireResume(OWNER, resumeId).currentVersionId())
                .isEqualTo(edited.id());
    }

    @Test
    @DisplayName("人工编辑：空白内容拒绝（400 40001），不产生新版本")
    void edit_blank_rejected() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());

        assertThatThrownBy(() -> service.createEditedVersion(
                OWNER, outcome.resume().id(), outcome.version().id(), "   "))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThat(versions.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("人工编辑：不能改他人简历（404），他人版本 id 也不可用")
    void edit_otherUsersResume_rejected() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());

        assertThatThrownBy(() -> service.createEditedVersion(
                8L, outcome.resume().id(), outcome.version().id(), "越权修改"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_NOT_FOUND));
        // 原始内容未变
        assertThat(service.listVersions(OWNER, outcome.resume().id())).hasSize(1);
    }

    @Test
    @DisplayName("人工编辑：版本 id 不属于该简历 → 404 40404（三元组校验）")
    void edit_versionMismatch_is40404() {
        ResumeService.UploadOutcome first = service.upload(OWNER, "a.docx", null, docx());

        assertThatThrownBy(() -> service.createEditedVersion(
                OWNER, first.resume().id(), 999_999L, "x"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("U-6 边界：199999 / 200000 字符通过；200001 拒绝（400 40001）")
    void edit_textLengthBoundary() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());
        long resumeId = outcome.resume().id();
        long baseVersionId = outcome.version().id();

        ResumeVersion at199999 = service.createEditedVersion(
                OWNER, resumeId, baseVersionId, "a".repeat(199_999));
        assertThat(at199999.content()).hasSize(199_999);

        ResumeVersion at200000 = service.createEditedVersion(
                OWNER, resumeId, at199999.id(), "b".repeat(200_000));
        assertThat(at200000.content()).hasSize(200_000);

        assertThatThrownBy(() -> service.createEditedVersion(
                OWNER, resumeId, at200000.id(), "c".repeat(200_001)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("200000")
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));

        // 200001 未产生新版本：版本数 = 1(parse) + 2(通过的两个)
        assertThat(versions.size()).isEqualTo(3);
    }

    @Test
    @DisplayName("U-6：字符计数按 UTF-16 码元（与已批准字符语义一致）——中文 200000 通过")
    void edit_textLengthCountsUtf16Units() {
        ResumeService.UploadOutcome outcome = service.upload(OWNER, "简历.docx", null, docx());
        ResumeVersion created = service.createEditedVersion(
                OWNER, outcome.resume().id(), outcome.version().id(), "中".repeat(200_000));

        assertThat(created.content()).hasSize(200_000);
    }

    // ------------------------------------------------------------------
    // 测试替身
    // ------------------------------------------------------------------

    /** 记录型存储替身：不落盘，记录 store/delete 调用。 */
    static class RecordingStorage implements ResumeStorage {
        final List<String> storedKeys = new ArrayList<>();
        final List<String> deletedKeys = new ArrayList<>();
        boolean failOnStore;

        @Override
        public String store(long userId, ResumeFileType type, byte[] content) {
            if (failOnStore) {
                throw new ResumeStorageException("模拟存储故障", new java.io.IOException("disk full"));
            }
            String key = "users/" + userId + "/" + java.util.UUID.randomUUID() + "." + type.extension();
            storedKeys.add(key);
            return key;
        }

        @Override
        public void delete(String key) {
            deletedKeys.add(key);
        }

        @Override
        public byte[] load(String key) {
            throw new UnsupportedOperationException("测试替身不提供读取");
        }
    }

    /** 可编程解析器替身。 */
    static class StubExtractor implements ResumeTextExtractor {
        final AtomicInteger calls = new AtomicInteger();
        ExtractionResult result = ExtractionResult.success("张三\n后端工程师");

        @Override
        public ExtractionResult extract(long userId, byte[] content, ResumeFileType type) {
            calls.incrementAndGet();
            return result;
        }
    }
}
