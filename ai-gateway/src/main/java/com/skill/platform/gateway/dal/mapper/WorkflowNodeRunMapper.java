package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.WorkflowNodeRun;
import org.apache.ibatis.annotations.Mapper;

/**
 * WorkflowNodeRun Mapper：编排节点运行。
 */
@Mapper
public interface WorkflowNodeRunMapper extends BaseMapper<WorkflowNodeRun> {
}
