package com.skill.platform.gateway;

import com.skill.platform.gateway.service.ConsumptionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

@SpringBootTest
@ActiveProfiles("local")
class ConsumptionDailyH2Test {

    @Autowired
    private ConsumptionService consumptionService;

    @Test
    void daily_runs_on_h2() {
        System.out.println("daily result = " + consumptionService.daily(
                new ConsumptionService.Criteria(LocalDateTime.now().minusDays(1), null, null, null)));
    }
}
