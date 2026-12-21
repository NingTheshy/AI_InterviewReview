package com.interview.interview.service.impl;

import com.interview.ai.service.ScoringService;
import com.interview.ai.service.TranscriptionService;
import com.interview.ai.dto.AsrSentence;
import com.interview.ai.dto.TranscriptionResult;
import com.interview.common.constant.InterviewStatus;
import com.interview.interview.entity.Interview;
import com.interview.interview.mapper.InterviewMapper;
import com.interview.interview.mapper.InterviewQuestionMapper;
import com.interview.interview.service.QuestionStandardCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * InterviewAsyncServiceImpl 单元测试
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("InterviewAsyncService 单元测试")
class InterviewAsyncServiceImplTest {

    @Mock
    private InterviewMapper interviewMapper;

    @Mock
    private InterviewQuestionMapper questionMapper;

    @Mock
    private TranscriptionService transcriptionService;

    @Mock
    private ScoringService scoringService;

    @Mock
    private ScoreResultParser scoreResultParser;

    @Mock
    private QuestionStandardCacheService standardCacheService;

    @InjectMocks
    private InterviewAsyncServiceImpl interviewAsyncService;

    private Interview testInterview;
    private static final Long TEST_INTERVIEW_ID = 100L;
    private Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("async-test");
        ReflectionTestUtils.setField(interviewAsyncService, "uploadDir", tempDir.toString());

        testInterview = new Interview();
        testInterview.setId(TEST_INTERVIEW_ID);
        testInterview.setStatus(InterviewStatus.PROCESSING.getCode());
        testInterview.setAudioFilePath("test-audio.wav");
        testInterview.setProcessingToken("test-token");
    }

    @Test
    @DisplayName("异步处理面试成功")
    void processInterview_Success() {
        when(interviewMapper.selectById(TEST_INTERVIEW_ID)).thenReturn(testInterview);
        when(interviewMapper.updateById(any(Interview.class))).thenReturn(1);
        when(interviewMapper.ownsTask(TEST_INTERVIEW_ID, "test-token")).thenReturn(1);
        when(transcriptionService.transcribeDetailedWithSnapshot(anyString(), isNull(), any())).thenReturn(
                new TranscriptionResult("面试对话文本",
                        List.of(new AsrSentence("面试对话文本", "0", "UNKNOWN", 0, 1000)), 1));
        when(standardCacheService.load(testInterview)).thenReturn(List.of());
        when(scoringService.analyzeWithRubricSnapshot(anyString(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), anyList()))
                .thenReturn("{\"overallScore\":85,\"questions\":[]}");
        when(scoreResultParser.parseAndSave(eq(testInterview), anyString(), eq("test-token"))).thenReturn(1);
        when(interviewMapper.completeTask(TEST_INTERVIEW_ID, "test-token")).thenReturn(1);

        interviewAsyncService.processInterview(TEST_INTERVIEW_ID, "test-token");

        verify(interviewMapper, atLeast(2)).updateById(any(Interview.class));
        verify(transcriptionService).transcribeDetailedWithSnapshot(anyString(), isNull(), any());
        verify(scoringService).analyzeWithRubricSnapshot(anyString(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), anyList());
        verify(scoreResultParser).parseAndSave(eq(testInterview), anyString(), eq("test-token"));
        verify(interviewMapper).completeTask(TEST_INTERVIEW_ID, "test-token");
    }

    @Test
    @DisplayName("信息修改后的重评失败保留旧评分，且不调用ASR")
    void reanalysisFailurePreservesPreviousScore() {
        testInterview.setOverallScore(65);
        testInterview.setTranscriptText("原始转写");
        testInterview.setTranscriptSegments("[]");
        when(interviewMapper.selectById(TEST_INTERVIEW_ID)).thenReturn(testInterview);
        when(interviewMapper.ownsTask(TEST_INTERVIEW_ID, "test-token")).thenReturn(1);
        when(standardCacheService.load(testInterview)).thenReturn(List.of());
        when(scoringService.analyzeWithRubricSnapshot(any(), any(), any(), any(), any(), any(), any(), anyList()))
                .thenThrow(new IllegalStateException("文本模型暂时不可用"));
        interviewAsyncService.reanalyzeInterview(TEST_INTERVIEW_ID, "test-token");
        org.junit.jupiter.api.Assertions.assertEquals(65, testInterview.getOverallScore());
        verify(interviewMapper).failReanalysis(eq(TEST_INTERVIEW_ID), eq("test-token"),
                eq(InterviewStatus.COMPLETED.getCode()), anyString());
        verifyNoInteractions(transcriptionService, scoreResultParser);
    }

    @Test
    @DisplayName("异步处理 - 面试记录不存在")
    void processInterview_NotFound() {
        when(interviewMapper.selectById(TEST_INTERVIEW_ID)).thenReturn(null);

        interviewAsyncService.processInterview(TEST_INTERVIEW_ID, "test-token");

        verify(interviewMapper, never()).updateById(any(Interview.class));
    }

    @Test
    @DisplayName("异步处理 - AI服务异常时标记失败")
    void processInterview_AiServiceError() {
        when(interviewMapper.selectById(TEST_INTERVIEW_ID)).thenReturn(testInterview);
        when(interviewMapper.updateById(any(Interview.class))).thenReturn(1);
        when(interviewMapper.ownsTask(TEST_INTERVIEW_ID, "test-token")).thenReturn(1);
        when(transcriptionService.transcribeDetailedWithSnapshot(anyString(), isNull(), any()))
                .thenThrow(new RuntimeException("AI服务不可用"));

        interviewAsyncService.processInterview(TEST_INTERVIEW_ID, "test-token");

        verify(interviewMapper).finishTaskWithError(eq(TEST_INTERVIEW_ID), eq("test-token"),
                eq(InterviewStatus.FAILED.getCode()), eq("PROCESSING_FAILED"), anyString());
    }
}
