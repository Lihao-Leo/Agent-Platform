package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentSessionMessage;
import org.apache.ibatis.annotations.Mapper;

/**
 * AgentSessionMessage Mapper：会话消息。
 */
@Mapper
public interface AgentSessionMessageMapper extends BaseMapper<AgentSessionMessage> {
}
