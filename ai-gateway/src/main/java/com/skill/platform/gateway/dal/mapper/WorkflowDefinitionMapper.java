package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.WorkflowDefinition;
import org.apache.ibatis.annotations.Mapper;

/**
 * WorkflowDefinition Mapper：编排定义 CRUD。
 */
@Mapper
public interface WorkflowDefinitionMapper extends BaseMapper<WorkflowDefinition> {
}
