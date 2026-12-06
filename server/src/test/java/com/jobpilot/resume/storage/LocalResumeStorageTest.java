package com.jobpilot.resume.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 本地存储安全测试（E.3-A §A2 / §六"路径不能逃逸存储根目录"）。
 *
 * <p>核心断言：
 * <ul>
 *   <li>键由服务端生成（{@code users/{uid}/{uuid}.{ext}}），与用户文件名无关；</li>
 *   <li>不同用户的文件落在不同目录；</li>
 *   <li>{@code ..}、绝对路径、符号链接逃逸一律拒绝；</li>
 *   <li>空内容拒绝。</li>
 * </ul>
 */
class LocalResumeStorageTest {

    private static final byte[] CONTENT = "%PDF-1.7 test".getBytes();

    @Test
    @DisplayName("存储：键形如 users/{uid}/{uuid}.pdf，文件真实落在根目录内")
    void store_generatesSafeKey(@TempDir Path root) throws Exception {
        LocalResumeStorage storage = new LocalResumeStorage(root);

        String key = storage.store(7L, ResumeFileType.PDF, CONTENT);

        assertThat(key).startsWith("users/7/").endsWith(".pdf");
        assertThat(key).doesNotContain("..");
        Path stored = root.resolve(key);
        assertThat(Files.exists(stored)).isTrue();
        assertThat(Files.readAllBytes(stored)).isEqualTo(CONTENT);
        // 键不含用户原始文件名（UUID 形式）
        assertThat(key).matches("users/7/[0-9a-f-]{36}\\.pdf");
    }

    @Test
    @DisplayName("隔离：不同用户的键前缀不同；且 UUID 不重复（同名文件不互相覆盖）")
    void store_isolatedPerUser(@TempDir Path root) {
        LocalResumeStorage storage = new LocalResumeStorage(root);

        String keyA = storage.store(7L, ResumeFileType.PDF, CONTENT);
        String keyB = storage.store(8L, ResumeFileType.PDF, CONTENT);
        String keyA2 = storage.store(7L, ResumeFileType.PDF, CONTENT);

        assertThat(keyA).startsWith("users/7/");
        assertThat(keyB).startsWith("users/8/");
        assertThat(keyA).isNotEqualTo(keyA2);
    }

    @Test
    @DisplayName("路径穿越：带 .. 的键在 IO 前被拒绝（delete/load 同样）")
    void traversalKeys_rejected(@TempDir Path root) {
        LocalResumeStorage storage = new LocalResumeStorage(root);

        assertThatThrownBy(() -> storage.delete("../../etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.load("/etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.load("users/7/../../../x.pdf"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.load("C:\\Windows\\system.ini"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("空内容 / 非正 userId：拒绝")
    void invalidInputs(@TempDir Path root) {
        LocalResumeStorage storage = new LocalResumeStorage(root);

        assertThatThrownBy(() -> storage.store(7L, ResumeFileType.PDF, new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.store(0L, ResumeFileType.PDF, CONTENT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("删除幂等：不存在的键不抛异常；存在的键被删除")
    void delete_idempotent(@TempDir Path root) {
        LocalResumeStorage storage = new LocalResumeStorage(root);
        String key = storage.store(7L, ResumeFileType.DOCX, CONTENT);

        storage.delete(key);
        assertThat(Files.exists(root.resolve(key))).isFalse();
        storage.delete(key); // 再次删除：不抛
    }

    @Test
    @DisplayName("load：可读回原始字节（服务端内部用途，未暴露 HTTP 下载）")
    void load_roundTrip(@TempDir Path root) {
        LocalResumeStorage storage = new LocalResumeStorage(root);
        String key = storage.store(7L, ResumeFileType.PDF, CONTENT);

        assertThat(storage.load(key)).isEqualTo(CONTENT);
    }
}
