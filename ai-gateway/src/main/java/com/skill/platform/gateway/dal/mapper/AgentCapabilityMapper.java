package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentCapability;
import org.apache.ibatis.annotations.Mapper;

/**
 * AgentCapability Mapper：能力标签字典 CRUD。
 */
@Mapper
public interface AgentCapabilityMapper extends BaseMapper<AgentCapability> {
}
