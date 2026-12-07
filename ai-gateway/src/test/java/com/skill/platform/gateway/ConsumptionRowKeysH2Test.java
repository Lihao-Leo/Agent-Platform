package com.skill.platform.gateway;

import com.skill.platform.gateway.dal.entity.ModelCall;
import com.skill.platform.gateway.dal.mapper.ModelCallMapper;
import com.skill.platform.gateway.service.ConsumptionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 消耗看板行键回归（H2 大写键 → 规范键）：daily/summary/by-model/taskLedger 键名
 * 与前端期望一致（camelCase / 蛇形分组键），预算用量读取不再因键缺失归零。
 */
@SpringBootTest
@ActiveProfiles("local")
class ConsumptionRowKeysH2Test {

    @Autowired
    private ConsumptionService consumptionService;
    @Autowired
    private ModelCallMapper modelCallMapper;

    @Test
    void rows_expose_frontend_expected_keys_on_h2() {
        ModelCall call = new ModelCall();
        call.setTaskId("task_keycheck_1");
        call.setTenantId("tenant-kc");
        call.setSkillCode("skill-kc");
        call.setSeq(1);
        call.setKind("chat");
        call.setAlias("llm-text");
        call.setProvider("mock");
        call.setPromptTokens(10);
        call.setCompletionTokens(20);
        call.setTotalTokens(30);
        call.setCostPoints(new java.math.BigDecimal("1.5"));
        call.setDurationMs(800L);
        call.setStatus("OK");
        modelCallMapper.insert(call);

        var since = LocalDateTime.now().minusHours(1);

        Map<String, Object> summary = consumptionService.summary(
                new ConsumptionService.Criteria(since, null, null, null));
        assertThat(summary).containsKeys("tokens", "costPoints", "calls", "failedCalls",
                "failedCost", "avgDurationMs", "models");
        assertThat(((Number) summary.get("tokens")).longValue()).isEqualTo(30);

        List<Map<String, Object>> daily = consumptionService.daily(
                new ConsumptionService.Criteria(since, null, null, null));
        assertThat(daily).isNotEmpty();
        assertThat(daily.get(0)).containsKeys("day", "tokens", "costPoints", "calls",
                "failedCalls", "failedCost");

        List<Map<String, Object>> byModel = consumptionService.byModel(
                new ConsumptionService.Criteria(since, null, null, null));
        assertThat(byModel.get(0)).containsKeys("alias", "provider", "costPoints");

        List<Map<String, Object>> bySkill = consumptionService.bySkill(
                new ConsumptionService.Criteria(since, null, null, null));
        assertThat(bySkill.get(0)).containsKeys("skill_code", "costPoints");

        var ledger = consumptionService.taskLedger(
                new ConsumptionService.Criteria(since, null, null, null), 1, 10);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) ledger.get("rows");
        assertThat(rows.get(0)).containsKeys("task_id", "calls", "tokens", "costPoints",
                "revenuePoints", "marginPoints", "pricingNote");
    }
}
