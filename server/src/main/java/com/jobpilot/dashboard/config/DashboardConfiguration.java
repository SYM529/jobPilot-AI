package com.jobpilot.dashboard.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.jobpilot.dashboard.repository.DashboardRepository;
import com.jobpilot.dashboard.service.DashboardService;

/** 工作台模块装配（E.11）：服务层 Bean（仓储为组件扫描的 JDBC 实现）。 */
@Configuration
public class DashboardConfiguration {

    @Bean
    public DashboardService dashboardService(DashboardRepository dashboardRepository) {
        return new DashboardService(dashboardRepository);
    }
}
