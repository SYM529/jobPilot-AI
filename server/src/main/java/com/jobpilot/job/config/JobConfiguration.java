package com.jobpilot.job.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.jobpilot.job.repository.JobProvenanceRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.job.service.JdExtractionService;
import com.jobpilot.job.service.JobService;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.service.ResumeUploadValidator;

/** 职位模块装配（E.3-B）：服务层 Bean（仓储为组件扫描的 JDBC 实现）。 */
@Configuration
public class JobConfiguration {

    @Bean
    public JobService jobService(JobRepository jobRepository,
            JobProvenanceRepository provenanceRepository) {
        return new JobService(jobRepository, provenanceRepository);
    }

    /** JD 文件提取：复用简历文档的校验与 AI 文本解析端口（只提取，不落库）。 */
    @Bean
    public JdExtractionService jdExtractionService(
            ResumeUploadValidator validator, ResumeTextExtractor extractor) {
        return new JdExtractionService(validator, extractor);
    }
}
