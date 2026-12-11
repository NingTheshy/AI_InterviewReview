package com.interview.ai.service.impl;

import com.interview.ai.factory.AiClientFactory;
import com.interview.ai.service.ScoringService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 所有面试统一使用量表评分。 */
@Service
@RequiredArgsConstructor
public class ScoringServiceImpl implements ScoringService {
    private final AiClientFactory aiClientFactory;
    private final RubricScoringService rubricScoringService;

    /**
     * 使用本任务冻结的文本客户端执行量表评分，避免处理中切换模型配置。
     */
    @Override
    public String analyzeWithRubricSnapshot(String text, String jdText, String resumeText,
                                            String positionTitle, String companyName, String industry,
                                            String encryptedSnapshot, List<SavedRubric> savedRubrics) {
        return rubricScoringService.analyzeWithClient(aiClientFactory.getLlmClientFromSnapshot(encryptedSnapshot),
                text, jdText, resumeText, positionTitle, companyName, industry, savedRubrics);
    }
}
