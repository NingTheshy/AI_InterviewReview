package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.interview.interview.entity.QuestionStandardCache;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface QuestionStandardCacheMapper extends BaseMapper<QuestionStandardCache> {
    int deletePersonalByInterview(@Param("interviewId") Long interviewId);
}
