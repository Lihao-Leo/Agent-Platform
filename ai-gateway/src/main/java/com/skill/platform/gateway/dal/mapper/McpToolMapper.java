package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.McpTool;
import org.apache.ibatis.annotations.Mapper;

/**
 * McpTool Mapper：工具聚合缓存。
 */
@Mapper
public interface McpToolMapper extends BaseMapper<McpTool> {
}
