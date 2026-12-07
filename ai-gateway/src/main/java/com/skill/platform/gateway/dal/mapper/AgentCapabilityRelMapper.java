package com.skill.platform.gateway.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.skill.platform.gateway.dal.entity.AgentCapabilityRel;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * AgentCapabilityRel Mapper：通用 CRUD 经 BaseMapper；
 * 路由打分 JOIN 查询（目录检索与 match 的数据源）。
 */
@Mapper
public interface AgentCapabilityRelMapper extends BaseMapper<AgentCapabilityRel> {

    /**
     * 候选打分检索：某租户可见（本租户全部 + 全平台 PUBLIC）的已发布默认版本，
     * 按「能力命中数 × weight」求和排序（同分按 id 倒序）。
     * capabilityCodes 为空时 score 恒 0，仅按 keyword/时间排序。
     * 投影用 Map 承载（对齐 ExecutionMapper.countRunningByTenant 模式）。
     */
    @Select("""
            <script>
            SELECT a.id AS agentId, a.tenant_id AS tenantId, a.agent_code AS agentCode, a.name,
                   a.description, a.icon_url AS iconUrl, a.default_version AS defaultVersion,
                   a.sla_config AS slaConfig, a.cost_tag AS costTag,
                   <choose>
                     <when test='capabilityCodes != null and capabilityCodes.size() > 0'>
                       COALESCE(SUM(CASE WHEN r.capability_code IN
                           <foreach collection='capabilityCodes' item='c' open='(' separator=',' close=')'>
                               #{c}
                           </foreach>
                           THEN r.weight ELSE 0 END), 0)
                     </when>
                     <otherwise>0</otherwise>
                   </choose> AS score
            FROM agent a
            JOIN agent_version av ON av.agent_id = a.id AND av.version = a.default_version
                                  AND av.status = 1
            LEFT JOIN agent_capability_rel r ON r.agent_version_id = av.id
            WHERE a.status = 1
              AND (a.visibility = 'PUBLIC' OR a.tenant_id = #{tenantId})
              <if test='keyword != null and keyword != ""'>
                AND (a.name LIKE CONCAT('%', #{keyword}, '%')
                     OR a.agent_code LIKE CONCAT('%', #{keyword}, '%')
                     OR a.description LIKE CONCAT('%', #{keyword}, '%'))
              </if>
            GROUP BY a.id, a.tenant_id, a.agent_code, a.name, a.description, a.icon_url,
                     a.default_version, a.sla_config, a.cost_tag
            ORDER BY score DESC, a.id DESC
            LIMIT #{limit}
            </script>
            """)
    List<Map<String, Object>> selectMatchCandidates(@Param("tenantId") String tenantId,
                                                    @Param("capabilityCodes") List<String> capabilityCodes,
                                                    @Param("keyword") String keyword,
                                                    @Param("limit") int limit);
}
