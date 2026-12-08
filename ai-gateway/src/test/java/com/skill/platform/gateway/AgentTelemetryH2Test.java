package com.skill.platform.gateway;

import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.dal.entity.AgentIoLog;
import com.skill.platform.gateway.service.LogQueryService;
import com.skill.platform.gateway.service.MaterialDtos.AgentIoEvent;
import com.skill.platform.gateway.service.MaterialDtos.AgentTelemetryReport;
import com.skill.platform.gateway.service.TelemetryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V3.8 运行侧遥测：Harness SDK 批量上报 → agent_io_log（H2）。
 * 鉴权（共享密钥）/ 错误隔离（坏事件不拖垮整批）/ 管理面查询。
 */
@SpringBootTest
@ActiveProfiles("local")
@TestPropertySource(properties = "skill-platform.remote-agent.internal-token=test-shared-secret")
class AgentTelemetryH2Test {

    @Autowired
    private TelemetryService telemetryService;

    @Autowired
    private LogQueryService logQueryService;

    private AgentIoEvent event(String tool, String status, String error) {
        return new AgentIoEvent("telemetry-e2e-agent", "1.0.0", tool, status,
                120L, error, "remote-mcp", Instant.now());
    }

    @Test
    void reportAgent_persists_events_and_queryable() {
        telemetryService.reportAgent("test-shared-secret", new AgentTelemetryReport(List.of(
                event("watsons_guide_chat", "SUCCEEDED", null),
                event("watsons_get_price", "FAILED", "商品不存在"))));

        var page = logQueryService.agentIoLogPage("telemetry-e2e-agent", null, null, null, 1, 20);
        assertEquals(2, page.getTotal());
        AgentIoLog failed = page.getRecords().stream()
                .filter(r -> "FAILED".equals(r.getStatus())).findFirst().orElseThrow();
        assertEquals("watsons_get_price", failed.getTool());
        assertEquals("商品不存在", failed.getErrorMessage());
        assertEquals("telemetry-e2e-agent", failed.getAgentCode());
    }

    @Test
    void reportAgent_bad_events_isolated() {
        // 单条坏事件（无 agentCode）被跳过，好事件照常入库
        telemetryService.reportAgent("test-shared-secret", new AgentTelemetryReport(List.of(
                new AgentIoEvent(null, null, "x", "SUCCEEDED", 1L, null, null, null),
                event("good_tool", "SUCCEEDED", null))));
        var page = logQueryService.agentIoLogPage("telemetry-e2e-agent", null, null, null, 1, 20);
        assertTrue(page.getTotal() >= 1);
        assertTrue(page.getRecords().stream().anyMatch(r -> "good_tool".equals(r.getTool())));
    }

    @Test
    void reportAgent_rejects_wrong_token() {
        BizException e = assertThrows(BizException.class, () ->
                telemetryService.reportAgent("wrong-token",
                        new AgentTelemetryReport(List.of(event("t", "SUCCEEDED", null)))));
        assertEquals(40101, e.errorCode().code());
    }

    @Test
    void reportAgent_empty_batch_is_noop() {
        telemetryService.reportAgent("test-shared-secret",
                new AgentTelemetryReport(List.of()));
    }
}
