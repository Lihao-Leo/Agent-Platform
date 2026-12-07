package com.skill.platform.gateway;

import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.service.MetricsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

@SpringBootTest
@ActiveProfiles("local")
class MetricsDashboardH2Test {

    @Autowired
    private MetricsService metricsService;
    @Autowired
    private ExecutionMapper executionMapper;

    @Test
    void dashboard_with_data_on_h2() {
        // 种子一条有 skill/错误码/完成时间的执行，复现有数据时的 NPE
        Execution e = new Execution();
        e.setTaskId("task_dash_" + System.currentTimeMillis());
        e.setAppKeyId("sk-dash");
        e.setTenantId("tenant-dash");
        e.setSkillCode("skill-dash");
        e.setSkillVersion("1.0.0");
        e.setPackageSha256("e".repeat(64));
        e.setStatus(Execution.STATUS_FAILED);
        e.setErrorCode("TIMEOUT");
        e.setCreatedBy("tester");
        executionMapper.insert(e);
        System.out.println("dashboard = " + metricsService.dashboard(24, 5));
    }
}
