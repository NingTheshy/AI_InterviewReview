package com.interview.admin.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/** 批量读取审计目标的当前名称；已删除目标由审计快照兜底。 */
@Mapper
public interface AdminAuditLookupMapper {

    List<ConfigLabel> selectConfigLabels(@Param("ids") Collection<Long> ids);

    @Data
    class ConfigLabel {
        private Long id;
        private String configName;
    }
}
