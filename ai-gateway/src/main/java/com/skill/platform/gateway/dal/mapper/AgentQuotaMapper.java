package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentQuota;
import org.apache.ibatis.annotations.Mapper;

/**
 * AgentQuota Mapper：per-Agent 配额。
 */
@Mapper
public interface AgentQuotaMapper extends BaseMapper<AgentQuota> {
}
