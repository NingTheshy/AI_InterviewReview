package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.interview.interview.entity.InterviewExperience;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface InterviewExperienceMapper extends BaseMapper<InterviewExperience> {
    Page<InterviewExperience> selectAdminPage(Page<InterviewExperience> page,
            @Param("title") String title, @Param("author") String author,
            @Param("company") String company, @Param("position") String position,
            @Param("moderation") String moderation, @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);
}
