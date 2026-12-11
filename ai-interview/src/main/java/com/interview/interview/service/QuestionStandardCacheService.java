package com.interview.interview.service;

import com.interview.ai.service.ScoringService;
import com.interview.interview.entity.Interview;

import java.util.List;

/** 标准答案与评分量表的隔离缓存。 */
public interface QuestionStandardCacheService {
    /**
     * 加载本任务可候选的历史标准，按模型与个性化作用域隔离。
     */
    List<ScoringService.SavedRubric> load(Interview interview);
    /**
     * 仅保存标准答案和量表，不缓存候选人的评估证据或分数。
     */
    void save(Interview interview, String scoreResultJson);
}
