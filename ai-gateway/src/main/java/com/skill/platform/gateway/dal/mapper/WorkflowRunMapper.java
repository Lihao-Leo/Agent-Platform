package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import org.apache.ibatis.annotations.Mapper;

/**
 * WorkflowRun Mapper：编排运行记录。
 */
@Mapper
public interface WorkflowRunMapper extends BaseMapper<WorkflowRun> {
}
