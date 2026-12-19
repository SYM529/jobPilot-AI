package com.jobpilot.job.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.jobpilot.job.repository.JobProvenanceRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.job.service.JdExtractionService;
import com.jobpilot.job.service.JdUrlImportService;
import com.jobpilot.job.service.JobService;
import com.jobpilot.job.service.RemoteOkJobSourceService;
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

    /** JD 链接导入：服务端抓取公开网页并提取正文（SSRF 防护内建，只提取、不落库）。 */
    @Bean
    public JdUrlImportService jdUrlImportService() {
        return new JdUrlImportService();
    }

    /** 公开职位源（P1-6，仅 RemoteOK）：搜索粗排 + 导入为职位（复用 JobService 校验/去重）。 */
    @Bean
    public RemoteOkJobSourceService remoteOkJobSourceService(JobService jobService) {
        return new RemoteOkJobSourceService(jobService);
    }
}
