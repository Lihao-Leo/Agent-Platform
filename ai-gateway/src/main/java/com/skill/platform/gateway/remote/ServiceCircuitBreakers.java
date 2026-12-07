package com.skill.platform.gateway.remote;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 依赖熔断器（V3.6）：滑动窗口失败率状态机——CLOSED → OPEN → HALF_OPEN → CLOSED。
 * 每个 key（remote-agent:{agentCode} / mcp:{serverCode}）独立一台；依赖故障时 fail-fast
 * 返回 503 语义，避免拖垮引擎线程池与评测批跑。进程内语义（多实例各自独立，与
 * Hystrix/Resilience4j 同代际方案一致；跨实例一致化为后续演进项）。
 */
@Component
public class ServiceCircuitBreakers {

    @Value("${skill-platform.circuit-breaker.window-size:10}")
    private int windowSize;

    @Value("${skill-platform.circuit-breaker.min-calls:5}")
    private int minCalls;

    @Value("${skill-platform.circuit-breaker.failure-rate:50}")
    private int failureRatePercent;

    @Value("${skill-platform.circuit-breaker.open-ms:15000}")
    private long openMs;

    @Value("${skill-platform.circuit-breaker.half-open-probes:3}")
    private int halfOpenProbes;

    private final ConcurrentHashMap<String, Breaker> breakers = new ConcurrentHashMap<>();

    public enum State { CLOSED, OPEN, HALF_OPEN }

    /** 调用前许可：OPEN 未到探测时间 → false（fail-fast）；到期转 HALF_OPEN 放行探测 */
    public boolean tryAcquire(String key) {
        return breakerFor(key).tryAcquire();
    }

    /** 记录结果，驱动状态机 */
    public void record(String key, boolean success) {
        breakerFor(key).record(success);
    }

    /** 重置（管理台手动合闸） */
    public void reset(String key) {
        breakers.remove(key);
    }

    /** 快照（管理面可见） */
    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> out = new ArrayList<>();
        breakers.forEach((key, breaker) -> {
            synchronized (breaker.lock) {
                int windowCount = breaker.window.size();
                int failures = 0;
                for (Boolean ok : breaker.window) {
                    if (!ok) failures++;
                }
                Map<String, Object> row = new java.util.LinkedHashMap<>();
                row.put("key", key);
                row.put("state", breaker.state.name());
                row.put("windowCount", windowCount);
                row.put("failureCount", failures);
                row.put("failureRatePercent", windowCount == 0 ? 0
                        : Math.round(failures * 100.0 / windowCount));
                row.put("openUntilMs", breaker.openUntil);
                row.put("lastTransitionAt", breaker.lastTransition);
                out.add(row);
            }
        });
        return out;
    }

    // ------------------------------------------------------------------
    // Breaker 状态机（非静态内部类：直接读取组件配置）
    // ------------------------------------------------------------------

    private Breaker breakerFor(String key) {
        return breakers.computeIfAbsent(key, k -> new Breaker());
    }

    private final class Breaker {

        private final Object lock = new Object();
        /** 结果环形窗口（按插入顺序，超窗移除最旧） */
        private final List<Boolean> window = new ArrayList<>();
        private State state = State.CLOSED;
        private long openUntil = 0;
        private int halfOpenSuccesses = 0;
        private long lastTransition = System.currentTimeMillis();

        boolean tryAcquire() {
            synchronized (lock) {
                long now = System.currentTimeMillis();
                switch (state) {
                    case CLOSED -> {
                        return true;
                    }
                    case OPEN -> {
                        if (now >= openUntil) {
                            // 探测期：放行有限探测
                            state = State.HALF_OPEN;
                            halfOpenSuccesses = 0;
                            lastTransition = now;
                            return true;
                        }
                        return false;
                    }
                    case HALF_OPEN -> {
                        return true;
                    }
                    default -> {
                        return true;
                    }
                }
            }
        }

        void record(boolean success) {
            synchronized (lock) {
                long now = System.currentTimeMillis();
                switch (state) {
                    case OPEN -> {
                        return; // 未授权探测的结果不记录
                    }
                    case HALF_OPEN -> {
                        if (success) {
                            halfOpenSuccesses++;
                            if (halfOpenSuccesses >= halfOpenProbes) {
                                toClosed(now);
                            }
                        } else {
                            toOpen(now);
                        }
                        return;
                    }
                    default -> { /* CLOSED：落窗口 */ }
                }
                window.add(success);
                while (window.size() > windowSize) {
                    window.remove(0);
                }
                if (window.size() >= minCalls) {
                    int failures = 0;
                    for (Boolean ok : window) {
                        if (!ok) failures++;
                    }
                    double rate = failures * 100.0 / window.size();
                    if (rate >= failureRatePercent) {
                        toOpen(now);
                    }
                }
            }
        }

        private void toOpen(long now) {
            state = State.OPEN;
            openUntil = now + openMs;
            window.clear();
            halfOpenSuccesses = 0;
            lastTransition = now;
        }

        private void toClosed(long now) {
            state = State.CLOSED;
            window.clear();
            openUntil = 0;
            halfOpenSuccesses = 0;
            lastTransition = now;
        }
    }
}
