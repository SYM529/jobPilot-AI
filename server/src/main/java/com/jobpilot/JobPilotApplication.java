package com.jobpilot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * JobPilot AI 后端启动入口（E.0 骨架）。
 *
 * <p>本阶段仅验证工程可编译、可启动；不包含任何业务功能
 * （认证、多租户、简历、岗位、审批等均属后续阶段）。
 */
@SpringBootApplication
public class JobPilotApplication {

    public static void main(String[] args) {
        SpringApplication.run(JobPilotApplication.class, args);
    }
}
