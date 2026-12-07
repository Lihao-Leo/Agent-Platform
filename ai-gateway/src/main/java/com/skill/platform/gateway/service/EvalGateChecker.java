package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.dal.entity.EvalDataset;
import com.skill.platform.gateway.dal.entity.EvalRun;
import com.skill.platform.gateway.dal.mapper.EvalDatasetMapper;
import com.skill.platform.gateway.dal.mapper.EvalRunMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 评测发布门禁（V3.5）：只读检查器（仅依赖 mappers，无 AgentService 依赖——避免循环）。
 * gate_enabled 且目标匹配的评测集，其「该版本最新达标 run」通过率须达到 min_pass_rate。
 */
@Component
@RequiredArgsConstructor
public class EvalGateChecker {

    private final EvalDatasetMapper datasetMapper;
    private final EvalRunMapper runMapper;

    /**
     * @param agentCode 被发布 Agent 编码
     * @param version   被发布版本（default_version）
     * @return 违规描述列表（空 = 通过）
     */
    public List<String> check(String agentCode, String version) {
        List<String> violations = new java.util.ArrayList<>();
        List<EvalDataset> gates = datasetMapper.selectList(
                new LambdaQueryWrapper<EvalDataset>()
                        .eq(EvalDataset::getGateEnabled, 1)
                        .eq(EvalDataset::getTargetAgentCode, agentCode)
                        .eq(EvalDataset::getStatus, 1));
        for (EvalDataset dataset : gates) {
            EvalRun latest = runMapper.selectOne(new LambdaQueryWrapper<EvalRun>()
                    .eq(EvalRun::getDatasetId, dataset.getId())
                    .eq(EvalRun::getTargetVersion, version)
                    .in(EvalRun::getStatus, EvalRun.STATUS_SUCCEEDED,
                            EvalRun.STATUS_PARTIAL, EvalRun.STATUS_FAILED)
                    .orderByDesc(EvalRun::getId).last("LIMIT 1"));
            if (latest == null) {
                violations.add("评测集「%s」(%s) 尚无针对版本 %s 的评测记录，请先运行评测"
                        .formatted(dataset.getName(), dataset.getDatasetCode(), version));
                continue;
            }
            Integer rate = latest.getPassRate();
            int min = dataset.getMinPassRate();
            if (rate == null || rate < min) {
                violations.add("评测集「%s」(%s) 通过率 %s%% < 门禁 %d%%（run=%s）"
                        .formatted(dataset.getName(), dataset.getDatasetCode(),
                                rate == null ? "N/A" : String.valueOf(rate), min, latest.getRunId()));
            }
        }
        return violations;
    }
}
