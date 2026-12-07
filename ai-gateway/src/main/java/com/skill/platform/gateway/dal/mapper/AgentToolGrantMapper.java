package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentToolGrant;
import org.apache.ibatis.annotations.Mapper;

/**
 * AgentToolGrant Mapper：per-Agent 工具授权。
 */
@Mapper
public interface AgentToolGrantMapper extends BaseMapper<AgentToolGrant> {
}
