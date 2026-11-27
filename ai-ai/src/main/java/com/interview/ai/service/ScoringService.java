package com.interview.ai.service;

import java.util.List;

/** 统一量表评分服务。 */
public interface ScoringService {
    record SavedRubric(String questionText, String referenceAnswer, String rubricDetail) {}

    String analyzeWithRubricSnapshot(String text, String jdText, String resumeText,
                                     String positionTitle, String companyName, String industry,
                                     String encryptedSnapshot, List<SavedRubric> savedRubrics);
}
