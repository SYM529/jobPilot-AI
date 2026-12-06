package com.jobpilot.resume.storage;

/** 文件存取失败（IO 层问题；服务层据此放弃流程，绝不伪造成功记录）。 */
public class ResumeStorageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ResumeStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
