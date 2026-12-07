package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentSession;
import org.apache.ibatis.annotations.Mapper;

/**
 * AgentSession Mapper：对话会话。
 */
@Mapper
public interface AgentSessionMapper extends BaseMapper<AgentSession> {
}
