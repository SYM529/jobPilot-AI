package com.jobpilot.user.service;

/**
 * 身份不可用（E.2-B4）。
 *
 * <p>语义分两种，但本阶段只可能由第一种触发：
 * <ol>
 *   <li><b>身份来源未接入</b> —— 认证尚未实现；</li>
 *   <li>请求未通过认证（未来由真实实现抛出）。</li>
 * </ol>
 *
 * <p><b>不得</b>把本异常转换为"匿名用户"或"默认用户"继续执行——那是伪造身份。
 */
public class IdentityUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IdentityUnavailableException(String message) {
        super(message);
    }
}
