package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AuditLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * AuditLog Mapper：审计日志（只写+查询）。
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {
}
