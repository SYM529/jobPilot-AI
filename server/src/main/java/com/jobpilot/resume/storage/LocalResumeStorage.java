package com.jobpilot.resume.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 本地文件系统存储（E.3-A 第一期实现）。
 *
 * <p><b>配置</b>：根目录来自 {@code app.resume.storage-root}
 * （{@code ResumeProperties}，默认 {@code var/resumes}，即工作目录下的相对路径）。
 * <b>绝不</b>放在 Web 静态资源目录（{@code src/main/resources/static}）下，
 * 也<b>不</b>写入 Git（{@code var/} 由 {@code .gitignore} 排除，见 E.3-A 报告）。
 *
 * <p><b>键生成</b>：{@code users/{userId}/{uuid}.{ext}} —— UUID 与用户文件名无关，
 * 原始文件名<b>永不</b>参与磁盘路径（防路径穿越 / 防同名覆盖 / 防信息泄露）。
 *
 * <p><b>路径安全</b>：所有路径经 {@code root.resolve(key).normalize()} 后必须仍以
 * 规范化根目录为前缀，否则拒绝（{@link IllegalArgumentException}）。
 * 拒绝发生在任何 IO 之前。
 */
public class LocalResumeStorage implements ResumeStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalResumeStorage.class);

    private final Path root;

    public LocalResumeStorage(Path root) {
        this.root = Objects.requireNonNull(root, "root 不能为 null").toAbsolutePath().normalize();
    }

    /** 规范化后的存储根目录（测试与排障用）。 */
    public Path root() {
        return root;
    }

    @Override
    public String store(long userId, ResumeFileType type, byte[] content) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("简历内容不能为空");
        }
        Objects.requireNonNull(type, "type 不能为 null");

        String key = "users/" + userId + "/" + UUID.randomUUID() + "." + type.extension();
        Path target = resolveInsideRoot(key);
        try {
            Files.createDirectories(target.getParent());
            // CREATE_NEW：UUID 理论上不会碰撞，但撞了就报错而不是静默覆盖
            Files.write(target, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            throw new ResumeStorageException("简历文件写入失败", ex);
        }
        // 日志只记键与字节数，不记文件名/内容（简历正文绝不入日志）
        log.info("resume file stored userId={} bytes={}", userId, content.length);
        return key;
    }

    @Override
    public void delete(String key) {
        Path target = resolveInsideRoot(key);
        try {
            boolean deleted = Files.deleteIfExists(target);
            log.info("resume file delete attempted deleted={}", deleted);
        } catch (IOException ex) {
            // 清理失败不掩盖原始失败：记录后继续（调用方已在处理主异常）
            log.warn("resume file delete failed", ex);
        }
    }

    @Override
    public byte[] load(String key) {
        Path target = resolveInsideRoot(key);
        try {
            return Files.readAllBytes(target);
        } catch (IOException ex) {
            throw new ResumeStorageException("简历文件读取失败", ex);
        }
    }

    /**
     * 键 → 根目录内的绝对路径；任何逃逸（{@code ..}、绝对路径、符号链接逃逸）都在 IO 前拒绝。
     *
     * <p>符号链接检查：若目标已存在且是符号链接，直接拒绝——否则 {@code normalize} 之后的
     * 前缀校验会被链接目标绕过。
     */
    private Path resolveInsideRoot(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("存储键不能为空白");
        }
        // 跨平台一致拒绝：任何反斜杠/盘符也视为非相对键（Linux 上 "C:\Windows\x" 会被
        // 当成根目录内的普通文件名，若只拦截前导 "/" 与 ".."，该断言只在 Windows 生效）。
        if (key.startsWith("/") || key.startsWith("\\") || key.contains("\\")
                || key.indexOf(':') >= 0 || key.contains("..")) {
            throw new IllegalArgumentException("存储键必须是根目录内的相对路径");
        }
        Path resolved = root.resolve(key).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("存储键逃逸出存储根目录");
        }
        if (Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)
                && Files.isSymbolicLink(resolved)) {
            throw new IllegalArgumentException("拒绝读写符号链接");
        }
        return resolved;
    }
}
