package com.jobpilot.resume.storage;

import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 简历原件存储抽象（E.3-A §A2）。
 *
 * <p>第一期实现为本地文件系统（{@link LocalResumeStorage}），接口保持可替换
 * （未来对象存储/签名 URL 只需新增实现，不动服务层）。
 *
 * <p><b>安全契约（实现必须遵守）</b>：
 * <ul>
 *   <li>键（key）由<b>服务端生成</b>，格式 {@code users/{userId}/{uuid}.{ext}}，
 *       <b>不得</b>使用用户原始文件名；</li>
 *   <li>任何读写路径都必须落在配置的存储根目录之内（resolve + normalize + 前缀校验），
 *       键中含 {@code ..}/绝对路径一律拒绝——这是"不允许任意文件读写"的执行点；</li>
 *   <li>键带 {@code users/{userId}/} 前缀：不同用户天然落在不同目录，
 *       跨用户读取需要先构造他人键（业务层拿不到他人键）。</li>
 * </ul>
 */
public interface ResumeStorage {

    /**
     * 保存原始字节并返回服务端生成的键。
     *
     * @param userId  归属用户（决定目录前缀）
     * @param type    文件类型（决定扩展名）
     * @param content 原始字节；<b>不得为空</b>
     * @return 存储键（相对路径，如 {@code users/7/2f0c…c1.pdf}）
     * @throws IllegalArgumentException 内容为空或 userId 非正
     * @throws ResumeStorageException   写盘失败（目录不可写、磁盘满等）
     */
    String store(long userId, ResumeFileType type, byte[] content);

    /**
     * 删除指定键的文件（用于"数据库创建失败时清理孤立文件"等补偿流程）。
     *
     * <p>幂等：文件不存在不抛异常。键非法（逃逸根目录）时拒绝并抛
     * {@link IllegalArgumentException}。
     */
    void delete(String key);

    /**
     * 读取指定键的原始字节。
     *
     * <p><b>本期不暴露 HTTP 下载端点</b>，此方法仅用于服务端内部（如未来重解析）；
     * 键非法时拒绝。
     */
    byte[] load(String key);
}
