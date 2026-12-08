package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentIoLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * AgentIoLog Mapper：通用 CRUD 经 BaseMapper（只写由 TelemetryService，只读由 LogQueryService）。
 */
@Mapper
public interface AgentIoLogMapper extends BaseMapper<AgentIoLog> {
}
