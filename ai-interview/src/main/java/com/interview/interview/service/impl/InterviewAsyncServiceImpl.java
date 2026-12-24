package com.interview.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.interview.ai.dto.AsrSentence;
import com.interview.ai.dto.AsrTranscriptionContext;
import com.interview.ai.dto.TranscriptionResult;
import com.interview.ai.service.ScoringService;
import com.interview.ai.service.impl.SpeakerRoleResolver;
import com.interview.ai.service.impl.DialogueTurnAssembler;
import com.interview.ai.service.TranscriptionService;
import com.interview.common.constant.ErrorCode;
import com.interview.common.constant.InterviewStatus;
import com.interview.common.exception.BusinessException;
import com.interview.interview.entity.Interview;
import com.interview.interview.entity.InterviewQuestion;
import com.interview.interview.mapper.InterviewMapper;
import com.interview.interview.mapper.InterviewQuestionMapper;
import com.interview.interview.service.InterviewAsyncService;
import com.interview.interview.service.QuestionStandardCacheService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 面试复盘的异步编排器。
 *
 * <p>该类只负责推进状态机和持久化各阶段产物，不在此处实现具体模型策略。处理顺序为：DashScope ASR
 * 结构化转写、标准答案与逐项比对、评分结果落库。任一阶段失败都会将面试标记为失败，
 * 以便前端轮询状态并允许用户重试。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewAsyncServiceImpl implements InterviewAsyncService {

    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final TranscriptionService transcriptionService;
    private final ScoringService scoringService;
    private final SpeakerRoleResolver speakerRoleResolver;
    private final ScoreResultParser scoreResultParser;
    private final QuestionStandardCacheService standardCacheService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${interview.file.upload-dir:./uploads}")
    private String uploadDir;

    /**
     * 在独立线程中执行一场面试的完整复盘流程。
     *
     * <p>每个处理阶段先更新 {@code processingStep}，再执行耗时操作，前端因而能够得到真实进度。
     * 转写文本、句子级 JSON 和音频时长须作为同一阶段产物保存；评分阶段使用带原始时间戳和
     * speakerId 的文本，避免模型虚构定位信息。</p>
     *
     * @param interviewId 待处理的面试记录 ID
     */
    @Override
    @Async("asyncExecutor")
    public void processInterview(Long interviewId) {
        String token = UUID.randomUUID().toString();
        // 启动恢复也必须先争抢租约，防止多个实例同时恢复同一条任务。
        if (interviewMapper.claimTask(interviewId, token, LocalDateTime.now().plusMinutes(5)) == 0) {
            log.info("面试任务仍被有效租约占用，跳过恢复: id={}", interviewId);
            return;
        }
        runPipeline(interviewId, token);
    }

    @Override
    @Async("asyncExecutor")
    public void processInterview(Long interviewId, String processingToken) {
        runPipeline(interviewId, processingToken);
    }

    /**
     * 推进转写、角色识别、问答评分与结果提交；每次外部调用后重新确认令牌归属。
     *
     * <p>失败仅由仍持有令牌的线程回写；已保存的转写可在重试时复用。</p>
     */
    private void runPipeline(Long interviewId, String processingToken) {
        log.info("开始异步处理面试: id={}", interviewId);
        // 1. 读取任务并核对执行令牌，过期线程或已被取消的任务不继续推进。
        Interview interview = interviewMapper.selectById(interviewId);
        if (interview == null) {
            log.error("面试记录不存在: id={}", interviewId);
            return;
        }
        if (processingToken == null || !processingToken.equals(interview.getProcessingToken())) {
            log.warn("任务令牌已失效，停止执行: interviewId={}", interviewId);
            return;
        }
        try {
            TranscriptionResult transcription;
            // 2. 已保存完整句子转写时复用，否则调用 ASR，避免阶段重试重复转写和计费。
            if (interview.getProcessingStep() != null && interview.getProcessingStep() >= 1
                    && interview.getTranscriptSegments() != null && !interview.getTranscriptSegments().isBlank()) {
                List<AsrSentence> sentences = objectMapper.readValue(interview.getTranscriptSegments(),
                        new TypeReference<List<AsrSentence>>() { });
                transcription = new TranscriptionResult(interview.getTranscriptText(), sentences,
                        interview.getAudioDuration());
                log.info("复用已完成的转写阶段: interviewId={}", interviewId);
            } else {
                updateStep(interview, 1, processingToken);
                String audioPath = Paths.get(uploadDir, interview.getAudioFilePath()).toString();
                AsrTranscriptionContext asrContext = AsrTranscriptionContext.forInterview(
                        interview.getPositionTitle(), interview.getIndustry(), interview.getJdText(), null);
                transcription = withLeaseRenewal(interviewId, processingToken, () ->
                        transcriptionService.transcribeDetailedWithSnapshot(
                                audioPath, interview.getAsrConfigSnapshot(), asrContext));
                String transcript = transcription.text();
                if (transcript == null || transcript.isBlank()) {
                    throw new BusinessException(ErrorCode.PROCESSING_FAILED.getCode(),
                            "语音转文字结果为空，请检查音频文件");
                }
                // 外部调用可能持续数分钟，落库前再次确认任务未被取消或接管。
                assertOwnership(interviewId, processingToken);
                interview.setTranscriptText(transcript);
                interview.setTranscriptSegments(objectMapper.writeValueAsString(transcription.sentences()));
                interview.setDialogueTurns(objectMapper.writeValueAsString(
                        DialogueTurnAssembler.assemble(transcription.sentences())));
                interview.setAudioDuration(transcription.audioDurationSeconds());
                interviewMapper.updateById(interview);
                log.info("语音转文字完成: interviewId={}, 长度={}, 句子数={}",
                        interviewId, transcript.length(), transcription.sentences().size());
            }

            // 3. ASR 只有匿名 speakerId；尽早解析角色，使轮询转写能显示面试官和应聘者。
            if (transcription.sentences().stream().map(AsrSentence::speakerId).filter(java.util.Objects::nonNull)
                    .distinct().limit(3).count() == 2
                    && transcription.sentences().stream().anyMatch(sentence -> "UNKNOWN".equals(sentence.speakerRole()))) {
                TranscriptionResult currentTranscription = transcription;
                transcription = withLeaseRenewal(interviewId, processingToken,
                        () -> speakerRoleResolver.resolve(currentTranscription, interview.getLlmConfigSnapshot()));
                assertOwnership(interviewId, processingToken);
                interview.setTranscriptText(transcription.text());
                interview.setTranscriptSegments(objectMapper.writeValueAsString(transcription.sentences()));
                interview.setDialogueTurns(objectMapper.writeValueAsString(
                        DialogueTurnAssembler.assemble(transcription.sentences())));
                interviewMapper.updateById(interview);
            }

            // 4. 识别问答、生成或复用参考标准，再比对回答并由服务端确定性计分。
            updateStep(interview, 2, processingToken);
            String jdText = interview.getJdText();
            String resumeText = interview.getResumeText();
            // 缓存只复用参考答案与量表，本轮候选人的回答仍需重新比对评分。
            List<ScoringService.SavedRubric> savedRubrics = standardCacheService.load(interview);
            TranscriptionResult transcriptionForScoring = transcription;
            String scoreResult = withLeaseRenewal(interviewId, processingToken, () ->
                    scoringService.analyzeWithRubricSnapshot(transcriptionForScoring.toScoringTranscript(), jdText, resumeText,
                            interview.getPositionTitle(), interview.getCompanyName(), interview.getIndustry(),
                            interview.getLlmConfigSnapshot(), savedRubrics));
            standardCacheService.save(interview, scoreResult);

            // 5. 在令牌校验及事务保护下保存评分；无可靠计分问题时保留问题并标记失败。
            updateStep(interview, 3, processingToken);
            assertOwnership(interviewId, processingToken);
            int scorableQuestionCount = scoreResultParser.parseAndSave(interview, scoreResult, processingToken);
            // 保留已识别的问题用于人工校正，但没有可靠问题时不能把整场任务标为成功。
            if (scorableQuestionCount == 0) {
                throw new BusinessException(ErrorCode.NO_SCORABLE_QUESTIONS.getCode(),
                        ErrorCode.NO_SCORABLE_QUESTIONS.getMessage());
            }

            // 6. 用带令牌的条件更新结束任务，防止取消或接管后的旧线程标记成功。
            updateStep(interview, 4, processingToken);
            if (interviewMapper.completeTask(interviewId, processingToken) == 0) {
                throw new IllegalStateException("面试任务令牌已失效，拒绝完成写入");
            }
            log.info("面试处理完成: id={}", interviewId);
        } catch (Exception e) {
            log.error("面试处理失败: id={}", interviewId, e);
            // 失去执行权的线程不得回写失败，否则可能覆盖新工作线程已经提交的状态。
            if (interviewMapper.ownsTask(interviewId, processingToken) > 0) {
                String errorCode = e instanceof BusinessException business
                        && business.getCode() == ErrorCode.NO_SCORABLE_QUESTIONS.getCode()
                        ? "NO_SCORABLE_QUESTIONS" : "PROCESSING_FAILED";
                interviewMapper.finishTaskWithError(interviewId, processingToken,
                        InterviewStatus.FAILED.getCode(), errorCode, limitMessage(e.getMessage()));
            }
        }
    }

    /**
     * 复用句子转写执行重评，成功后事务替换结果；失败保留旧评分并记录重评错误。
     */
    @Override
    @Async("asyncExecutor")
    public void reanalyzeInterview(Long interviewId, String processingToken) {
        Interview interview = interviewMapper.selectById(interviewId);
        if (interview == null || processingToken == null
                || !processingToken.equals(interview.getProcessingToken())) {
            return;
        }
        // 以重评前是否有分数决定失败回退状态，避免一次重评失败让可用旧结果消失。
        boolean hadReliableResult = interview.getOverallScore() != null;
        try {
            List<AsrSentence> sentences = objectMapper.readValue(interview.getTranscriptSegments(),
                    new TypeReference<List<AsrSentence>>() { });
            TranscriptionResult transcription = new TranscriptionResult(interview.getTranscriptText(), sentences,
                    interview.getAudioDuration());
            if (sentences.stream().map(AsrSentence::speakerId).filter(java.util.Objects::nonNull)
                    .distinct().limit(3).count() == 2
                    && sentences.stream().anyMatch(sentence -> "UNKNOWN".equals(sentence.speakerRole()))) {
                transcription = withLeaseRenewal(interviewId, processingToken,
                        () -> speakerRoleResolver.resolve(new TranscriptionResult(interview.getTranscriptText(), sentences,
                                interview.getAudioDuration()), interview.getLlmConfigSnapshot()));
                interview.setTranscriptText(transcription.text());
                interview.setTranscriptSegments(objectMapper.writeValueAsString(transcription.sentences()));
                interview.setDialogueTurns(objectMapper.writeValueAsString(
                        DialogueTurnAssembler.assemble(transcription.sentences())));
            }
            updateStep(interview, 2, processingToken);
            List<ScoringService.SavedRubric> savedRubrics = standardCacheService.load(interview);
            TranscriptionResult transcriptionForScoring = transcription;
            String scoreResult = withLeaseRenewal(interviewId, processingToken, () ->
                    scoringService.analyzeWithRubricSnapshot(transcriptionForScoring.toScoringTranscript(), interview.getJdText(),
                            interview.getResumeText(), interview.getPositionTitle(), interview.getCompanyName(), interview.getIndustry(),
                            interview.getLlmConfigSnapshot(), savedRubrics));
            standardCacheService.save(interview, scoreResult);
            // 在替换旧结果之前拦截全量低置信度结果，旧问题及评分不受影响。
            if (objectMapper.readTree(scoreResult).path("scorableQuestionCount").asInt(0) == 0) {
                throw new BusinessException(ErrorCode.NO_SCORABLE_QUESTIONS.getCode(),
                        ErrorCode.NO_SCORABLE_QUESTIONS.getMessage());
            }
            updateStep(interview, 3, processingToken);
            scoreResultParser.parseAndCompleteReanalysis(interview, scoreResult, processingToken);
        } catch (Exception e) {
            log.error("说话人校正后重新分析失败: interviewId={}", interviewId, e);
            if (interviewMapper.ownsTask(interviewId, processingToken) > 0) {
                interviewMapper.failReanalysis(interviewId, processingToken,
                        hadReliableResult ? InterviewStatus.COMPLETED.getCode() : InterviewStatus.FAILED.getCode(),
                        limitMessage(e.getMessage()));
            }
        }
    }

    /** 持久化当前阶段，作为轮询接口的唯一进度来源。 */
    private void updateStep(Interview interview, int step, String processingToken) {
        assertOwnership(interview.getId(), processingToken);
        interview.setProcessingStep(step);
        interview.setHeartbeatAt(LocalDateTime.now());
        interview.setLeaseExpiresAt(LocalDateTime.now().plusMinutes(5));
        interviewMapper.updateById(interview);
    }

    /**
     * 写入前检查令牌仍属于当前线程；取消、删除或接管后必须中止后续处理。
     */
    private void assertOwnership(Long interviewId, String processingToken) {
        if (interviewMapper.ownsTask(interviewId, processingToken) == 0) {
            throw new IllegalStateException("面试任务已被其他工作线程接管");
        }
    }

    /**
     * 外部模型调用期间每 30 秒续租；调用返回后再次确认令牌，结束时关闭续租线程。
     */
    private <T> T withLeaseRenewal(Long interviewId, String token, Callable<T> operation) throws Exception {
        AtomicBoolean lost = new AtomicBoolean(false);
        ScheduledExecutorService renewer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "interview-lease-renewer");
            thread.setDaemon(true);
            return thread;
        });
        // 独立心跳线程在模型请求阻塞时仍可续租，不以模型调用耗时判断任务已经失联。
        renewer.scheduleAtFixedRate(() -> {
            if (interviewMapper.heartbeat(interviewId, token, LocalDateTime.now().plusMinutes(5)) == 0) lost.set(true);
        }, 30, 30, TimeUnit.SECONDS);
        try {
            // 无法中断的外部请求即使正常返回，也必须通过租约和令牌检查后才能继续。
            T result = operation.call();
            if (lost.get()) throw new IllegalStateException("面试任务租约已失效");
            assertOwnership(interviewId, token);
            return result;
        } finally {
            renewer.shutdownNow();
        }
    }

    private String limitMessage(String message) {
        String value = message == null ? "面试处理失败" : message;
        return value.length() > 1000 ? value.substring(0, 1000) : value;
    }
}
