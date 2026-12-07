package com.skill.platform.gateway;

import com.skill.platform.gateway.remote.ServiceCircuitBreakers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.UUID;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 熔断器状态机测试（V3.6）：CLOSED→OPEN（失败率达标）→fail-fast→HALF_OPEN→成功合闸。
 * 小窗口参数（窗口 4 / 最少 3 / 失败率 50% / 打开 300ms）加速验证。
 */
@SpringBootTest
@ActiveProfiles("local")
@TestPropertySource(properties = {
        "skill-platform.circuit-breaker.window-size=4",
        "skill-platform.circuit-breaker.min-calls=3",
        "skill-platform.circuit-breaker.failure-rate=50",
        "skill-platform.circuit-breaker.open-ms=300",
        "skill-platform.circuit-breaker.half-open-probes=2",
})
class ServiceCircuitBreakersTest {

    @Autowired
    private ServiceCircuitBreakers breakers;

    @Test
    void state_machine_transitions() throws Exception {
        String key = "test-" + uuid();

        // CLOSED：成功放行
        assertThat(breakers.tryAcquire(key)).isTrue();

        // 窗口未满不熔断：3 次里 1 失败（33% < 50%）
        breakers.record(key, true);
        breakers.record(key, false);
        breakers.record(key, true);
        assertThat(breakers.tryAcquire(key)).isTrue();

        // 第 4 次失败 → 失败率 50% 达标 → OPEN
        breakers.record(key, false);
        assertThat(breakers.tryAcquire(key)).isFalse();

        // OPEN 期间 fail-fast
        assertThat(breakers.tryAcquire(key)).isFalse();

        // 300ms 后 → HALF_OPEN 放行探测
        Thread.sleep(350);
        assertThat(breakers.tryAcquire(key)).isTrue();

        // 探测成功 ×2 → 合闸 CLOSED
        breakers.record(key, true);
        breakers.record(key, true);
        assertThat(breakers.tryAcquire(key)).isTrue();

        // 快照可见
        List<Map<String, Object>> snap = breakers.snapshot();
        assertThat(snap).anyMatch(m -> m.get("key").equals(key)
                && "CLOSED".equals(m.get("state")));
    }

    @Test
    void half_open_failure_reopens() throws Exception {
        String key = "test-" + uuid();
        for (int i = 0; i < 4; i++) {
            breakers.record(key, false);
        }
        assertThat(breakers.tryAcquire(key)).isFalse();
        Thread.sleep(350);
        // HALF_OPEN 探测失败 → 重新 OPEN
        assertThat(breakers.tryAcquire(key)).isTrue();
        breakers.record(key, false);
        assertThat(breakers.tryAcquire(key)).isFalse();
    }

    @Test
    void reset_reopens_gate() throws Exception {
        String key = "test-" + uuid();
        for (int i = 0; i < 4; i++) {
            breakers.record(key, false);
        }
        assertThat(breakers.tryAcquire(key)).isFalse();
        breakers.reset(key);
        assertThat(breakers.tryAcquire(key)).isTrue();
    }

    private String uuid() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
