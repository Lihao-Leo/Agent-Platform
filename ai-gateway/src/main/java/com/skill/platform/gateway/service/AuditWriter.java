package com.skill.platform.gateway.service;

import com.skill.platform.gateway.dal.entity.AuditLog;
import com.skill.platform.gateway.dal.mapper.AuditLogMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 审计写入器（V3.6）：有界队列 + 单消费线程 + 批量落库。
 *
 * <p>生产语义：审计绝不阻塞请求线程；队列满时丢弃最旧并计数（丢弃本身可观测——
 * WARN 每 30s 汇总）。消费线程批量插入（≤100 条/批），短暂 DB 抖动由队列缓冲吸收。
 */
@Slf4j
@Component
public class AuditWriter {

    private static final int QUEUE_CAPACITY = 10_000;
    private static final int BATCH_SIZE = 100;

    private final AuditLogMapper auditLogMapper;
    private final BlockingQueue<AuditLog> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong lastDroppedLogged = new AtomicLong();

    /** 单消费线程：批量插入 */
    private final ThreadPoolExecutor consumer = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(1),
            (r) -> new Thread(r, "audit-writer"));

    public AuditWriter(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
        consumer.submit(this::drainLoop);
    }

    /** 非阻塞入队：满则丢弃最旧（保新弃旧），丢弃量可观测 */
    public void enqueue(AuditLog entry) {
        while (!queue.offer(entry)) {
            queue.poll();
            long n = dropped.incrementAndGet();
            // 每 500 条丢一 WARN（避免日志风暴）
            if (n - lastDroppedLogged.get() >= 500
                    && lastDroppedLogged.compareAndSet(n - 500, n)) {
                log.warn("audit queue saturated, dropped oldest: totalDropped={}", n);
            }
        }
    }

    /** 消费主循环：攒批插入 */
    private void drainLoop() {
        List<AuditLog> batch = new ArrayList<>(BATCH_SIZE);
        while (true) {
            try {
                AuditLog first = queue.poll(1, TimeUnit.SECONDS);
                if (first == null) {
                    flush(batch);
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, BATCH_SIZE - 1);
                flush(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                flush(batch);
                return;
            } catch (Exception e) {
                log.error("audit drain loop error", e);
            }
        }
    }

    private void flush(List<AuditLog> batch) {
        if (batch.isEmpty()) {
            return;
        }
        try {
            for (AuditLog entry : batch) {
                try {
                    auditLogMapper.insert(entry);
                } catch (Exception e) {
                    // 单条失败不阻断整批（审计尽力而为，丢弃有日志）
                    log.warn("audit insert failed: path={}", entry.getPath());
                }
            }
        } finally {
            batch.clear();
        }
    }

    public long droppedCount() {
        return dropped.get();
    }

    @PreDestroy
    public void shutdown() {
        consumer.shutdownNow();
        // 尽力清空剩余
        List<AuditLog> rest = new ArrayList<>(queue.size());
        queue.drainTo(rest);
        for (AuditLog entry : rest) {
            try {
                auditLogMapper.insert(entry);
            } catch (Exception ignore) {
                // 停机期放弃
            }
        }
    }
}
