package com.interview.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.interview.interview.dto.InterviewInformationRequest;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.interview.ai.audio.AudioPreprocessor;
import com.interview.ai.dto.AsrSentence;
import com.interview.ai.service.impl.DialogueTurnAssembler;
import com.interview.ai.factory.AiClientFactory;
import com.interview.common.constant.ErrorCode;
import com.interview.common.constant.ConfigType;
import com.interview.common.constant.InterviewStatus;
import com.interview.common.exception.BusinessException;
import com.interview.common.result.PageResult;
import com.interview.interview.dto.InterviewDetailResponse;
import com.interview.interview.dto.InterviewListResponse;
import com.interview.interview.dto.InterviewStatusResponse;
import com.interview.interview.dto.SpeakerRoleMappingRequest;
import com.interview.interview.entity.Interview;
import com.interview.interview.entity.InterviewQuestion;
import com.interview.interview.entity.UserResume;
import com.interview.interview.mapper.InterviewMapper;
import com.interview.interview.mapper.InterviewQuestionMapper;
import com.interview.interview.service.InterviewAsyncService;
import com.interview.interview.service.InterviewService;
import com.interview.interview.service.ResumeService;
import com.interview.interview.service.ExperienceService;
import com.interview.common.utils.FileUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 面试服务实现类
 * <p>
 * 提供面试记录的完整生命周期管理：
 * <ul>
 *   <li>upload - 上传面试材料并触发异步处理</li>
 *   <li>list - 分页查询用户面试记录</li>
 *   <li>getDetail - 获取面试详情（含权限校验）</li>
 *   <li>delete - 软删除面试记录</li>
 *   <li>getStatus - 查询处理进度</li>
 *   <li>retry - 重新处理失败的面试</li>
 * </ul>
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewServiceImpl implements InterviewService {

    private static final Set<String> INTERVIEW_TYPES = Set.of(
            "coding", "behavioral", "system_design", "comprehensive");
    private static final Set<String> SORT_FIELDS = Set.of("createdAt", "overallScore");

    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final InterviewAsyncService interviewAsyncService;
    private final ResumeService resumeService;
    private final ExperienceService experienceService;
    private final AudioPreprocessor audioPreprocessor;
    private final AiClientFactory aiClientFactory;
    private final ObjectMapper objectMapper;

    @Value("${interview.file.upload-dir:./uploads}")
    private String uploadDir;

    @Value("${interview.file.base-url:/files}")
    private String baseUrl;

    /**
     * 使用默认面试轮次与时间创建任务；材料校验和持久化由完整重载统一处理。
     */
    @Override
    @Transactional
    public Long upload(Long userId, MultipartFile audioFile, Long resumeId,
                       String jdText, String title, String companyName,
                       String positionTitle, String industry, String interviewType) {
        return upload(userId, audioFile, resumeId, jdText, title, companyName,
                positionTitle, industry, interviewType, null, null);
    }

    /**
     * 校验音频、岗位、JD 和可用简历后创建异步面试任务。
     *
     * <p>创建时保存简历正文与模型配置快照；音频探测或数据库写入失败时清理新文件。
     * 异步执行必须等待事务提交，避免后台读到未提交的记录。</p>
     *
     * @return 新建面试 ID
     */
    @Override
    @Transactional
    public Long upload(Long userId, MultipartFile audioFile, Long resumeId,
                       String jdText, String title, String companyName,
                       String positionTitle, String industry, String interviewType,
                       String interviewRound, LocalDateTime interviewAt) {
        // 1. 校验音频声明、岗位、JD 和面试类型，先拒绝缺少必要材料的创建请求。
        FileUtil.validateAudioFile(audioFile);
        if (jdText == null || jdText.isBlank()) {
            throw badRequest("岗位JD不能为空");
        }
        if (positionTitle == null || positionTitle.isBlank()) {
            throw badRequest("岗位名称不能为空");
        }
        if (interviewType == null || !INTERVIEW_TYPES.contains(interviewType.trim().toLowerCase())) {
            throw badRequest("面试类型只能是coding、behavioral、system_design或comprehensive");
        }
        interviewType = interviewType.trim().toLowerCase();
        positionTitle = positionTitle.trim();
        companyName = trimToNull(companyName);
        industry = trimToNull(industry);
        interviewRound = trimToNull(interviewRound);
        if (interviewRound != null && interviewRound.length() > 50) throw badRequest("面试轮次不能超过50字");

        // 2. 确认简历归属及解析结果，避免任务启动后才发现缺少个性化评分材料。
        UserResume resume = resumeService.requireReady(resumeId, userId);

        Interview active = interviewMapper.selectActiveForUpdate(userId);
        if (active != null) {
            throw new BusinessException(ErrorCode.INTERVIEW_PROCESSING.getCode(),
                    "当前已有面试正在处理中，请完成或等待失败后再开始新的面试");
        }
        // 3. 冻结本次调用配置，管理员随后修改默认模型不会改变已创建任务的执行上下文。
        String asrSnapshot = aiClientFactory.snapshotDefault(ConfigType.ASR);
        String llmSnapshot = aiClientFactory.snapshotDefault(ConfigType.LLM);

        String audioFileName = FileUtil.generateFileName(audioFile.getOriginalFilename());
        Path savedAudio;
        try {
            savedAudio = FileUtil.saveFile(audioFile, uploadDir, audioFileName);
        } catch (IOException e) {
            log.error("保存音频文件失败", e);
            throw new BusinessException(ErrorCode.BAD_REQUEST.getCode(), "文件保存失败");
        }

        int audioDuration;
        try {
            // 4. 以实际媒体探测结果判定时长，不能仅依赖扩展名或浏览器提交的音频信息。
            double duration = audioPreprocessor.probeDuration(savedAudio);
            if (duration > 7200D) {
                throw new BusinessException(ErrorCode.AUDIO_DURATION_EXCEEDED.getCode(),
                        ErrorCode.AUDIO_DURATION_EXCEEDED.getMessage());
            }
            audioDuration = (int) Math.ceil(duration);
        } catch (RuntimeException e) {
            // 文件系统不参与数据库事务；校验失败必须主动清理已落盘的音频。
            try {
                Files.deleteIfExists(savedAudio);
            } catch (IOException cleanupError) {
                log.warn("清理未创建任务的音频失败: {}", savedAudio, cleanupError);
            }
            throw e;
        }

        // 5. 保存面试信息、简历正文快照和本轮任务状态，后续原简历移除不影响历史复盘。
        Interview interview = new Interview();
        interview.setUserId(userId);
        interview.setTitle(defaultTitle(title, companyName, positionTitle));
        interview.setCompanyName(companyName);
        interview.setPositionTitle(positionTitle);
        interview.setIndustry(industry);
        interview.setInterviewRound(interviewRound);
        interview.setInterviewAt(interviewAt);
        interview.setInterviewType(interviewType);
        interview.setResumeId(resume.getId());
        interview.setJdText(jdText);
        interview.setAudioFilePath(audioFileName);
        interview.setAudioFileSize(audioFile.getSize());
        interview.setAudioDuration(audioDuration);
        // 保留旧字段作为历史兼容快照；简历主数据由 user_resume 管理。
        interview.setResumeFilePath(resume.getFilePath());
        interview.setResumeText(resume.getParsedText());
        interview.setStatus(InterviewStatus.PROCESSING.getCode());
        interview.setProcessingStep(0);
        // 令牌标识本轮执行，租约限定占用时间；后续取消或接管会使旧线程失去写入资格。
        interview.setProcessingToken(UUID.randomUUID().toString());
        interview.setHeartbeatAt(LocalDateTime.now());
        interview.setLeaseExpiresAt(LocalDateTime.now().plusMinutes(5));
        interview.setAsrConfigSnapshot(asrSnapshot);
        interview.setLlmConfigSnapshot(llmSnapshot);

        try {
            interviewMapper.insert(interview);
        } catch (RuntimeException e) {
            try {
                Files.deleteIfExists(savedAudio);
            } catch (IOException cleanupError) {
                log.warn("清理数据库写入失败后的音频失败: {}", savedAudio, cleanupError);
            }
            throw e;
        }

        // 6. 先提交面试记录再投递任务，防止异步线程查询不到尚未提交的数据。
        submitAfterCommit(interview.getId(), interview.getProcessingToken());

        log.info("面试记录创建成功: id={}, title={}", interview.getId(), title);
        return interview.getId();
    }

    /** 确保异步线程只能在面试记录事务提交后读取任务。 */
    private void submitAfterCommit(Long interviewId, String token) {
        Runnable submit = () -> {
            try {
                interviewAsyncService.processInterview(interviewId, token);
            } catch (RuntimeException e) {
                log.error("提交面试异步任务失败: interviewId={}", interviewId, e);
                Interview failed = interviewMapper.selectById(interviewId);
                // 只回写本轮提交失败，避免把已经重试或接管的新任务误标为失败。
                if (failed != null && token.equals(failed.getProcessingToken())) {
                    failed.setStatus(InterviewStatus.FAILED.getCode());
                    failed.setLastErrorCode("TASK_REJECTED");
                    failed.setErrorMessage("系统任务队列繁忙，请稍后重试");
                    interviewMapper.updateById(failed);
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit.run();
                }
            });
        } else {
            submit.run();
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * 实现逻辑：
     * 1. 按用户 ID 过滤
     * 2. 支持公司名称、职位、行业、面试类型的组合筛选
     * 3. 默认按创建时间倒序排列
     * 4. 转换为 InterviewListResponse，不返回敏感数据
     * </p>
     */
    @Override
    public PageResult<InterviewListResponse> list(Long userId, int page, int size,
                                                   String companyName, String positionTitle,
                                                   String industry, String interviewType,
                                                   String keyword, Integer status, String sortBy) {
        if (sortBy == null || sortBy.isBlank()) sortBy = "createdAt";
        if (page < 1 || size < 1 || size > 100) {
            throw badRequest("分页参数不合法，page至少为1且size范围为1-100");
        }
        if (!SORT_FIELDS.contains(sortBy)) {
            throw badRequest("不支持的排序字段");
        }
        if (status != null && !Set.of(0, 1, 2, 3).contains(status)) {
            throw badRequest("面试状态不合法");
        }
        Page<Interview> pageParam = new Page<>(page, size);
        LambdaQueryWrapper<Interview> wrapper = new LambdaQueryWrapper<>();

        // 将归属条件放在所有筛选条件之外，关键词的 OR 查询不能扩大到其他用户的数据。
        wrapper.eq(Interview::getUserId, userId);

        if (companyName != null && !companyName.isEmpty()) {
            wrapper.like(Interview::getCompanyName, companyName);
        }
        if (positionTitle != null && !positionTitle.isEmpty()) {
            wrapper.like(Interview::getPositionTitle, positionTitle);
        }
        if (industry != null && !industry.isEmpty()) {
            wrapper.eq(Interview::getIndustry, industry);
        }
        if (interviewType != null && !interviewType.isEmpty()) {
            wrapper.eq(Interview::getInterviewType, interviewType);
        }
        if (status != null) wrapper.eq(Interview::getStatus, status);
        if (keyword != null && !keyword.isBlank()) {
            wrapper.and(w -> w.like(Interview::getTitle, keyword.trim())
                    .or().like(Interview::getCompanyName, keyword.trim())
                    .or().like(Interview::getPositionTitle, keyword.trim()));
        }

        // 排序
        if ("overallScore".equals(sortBy)) {
            wrapper.orderByDesc(Interview::getOverallScore);
        } else {
            wrapper.orderByDesc(Interview::getCreatedAt);
        }

        Page<Interview> result = interviewMapper.selectPage(pageParam, wrapper);

        List<InterviewListResponse> records = result.getRecords().stream()
                .map(this::toInterviewListResponse)
                .collect(Collectors.toList());

        return new PageResult<>(records, result.getTotal(), page, size);
    }

    /**
     * {@inheritDoc}
     * <p>
     * 实现逻辑：
     * 1. 校验面试存在性及用户所有权
     * 2. 查询关联的问题列表
     * 3. 转换为 InterviewDetailResponse
     * </p>
     */
    @Override
    public InterviewDetailResponse getDetail(Long id, Long userId) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (!interview.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(),
                    ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        }

        return buildDetail(interview);
    }

    /**
     * 供已通过管理端权限校验的调用方读取完整复盘；允许查看尚未物理清理的回收站记录。
     */
    @Override
    public InterviewDetailResponse getDetailForAdmin(Long id) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) interview = interviewMapper.selectDeletedById(id);
        if (interview == null || interview.getPurgedAt() != null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        return buildDetail(interview);
    }

    /**
     * 将有效与已归档问题分别返回，保留重新分析前的问题及其用户笔记。
     */
    private InterviewDetailResponse buildDetail(Interview interview) {
        Long id = interview.getId();
        // 查询问题列表
        LambdaQueryWrapper<InterviewQuestion> questionWrapper = new LambdaQueryWrapper<>();
        questionWrapper.eq(InterviewQuestion::getInterviewId, id);
        questionWrapper.orderByAsc(InterviewQuestion::getQuestionIndex);
        List<InterviewQuestion> questions = questionMapper.selectList(questionWrapper);
        // 归档问题仍承载原笔记；只从当前评分列表移出，不在读取详情时删除。
        List<InterviewQuestion> activeQuestions = questions.stream()
                .filter(q -> q.getIsActive() == null || q.getIsActive() == 1).toList();
        List<InterviewQuestion> archivedQuestions = questions.stream()
                .filter(q -> Integer.valueOf(0).equals(q.getIsActive())).toList();
        return toInterviewDetailResponse(interview, activeQuestions, archivedQuestions);
    }

    /**
     * {@inheritDoc}
     * <p>
     * 实现逻辑：校验面试存在性及用户所有权后执行软删除。
     * </p>
     */
    @Override
    @Transactional
    public void delete(Long id, Long userId) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (!interview.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(),
                    ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        }

        // 回收站只修改删除状态及保留期限，原音频和评分留待恢复或到期清理。
        if (interviewMapper.moveToRecycleBin(id, userId) == 0) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        log.info("删除面试记录: id={}, userId={}", id, userId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public InterviewStatusResponse getStatus(Long id, Long userId) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (!interview.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(),
                    ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        }

        // 计算进度百分比
        int progress = calculateProgress(interview.getStatus(), interview.getProcessingStep());

        return InterviewStatusResponse.builder()
                .status(interview.getStatus())
                .processingStep(interview.getProcessingStep())
                .processingStepName(getStepName(interview.getProcessingStep()))
                .progress(progress)
                .errorCode(interview.getLastErrorCode())
                .errorMessage(interview.getErrorMessage())
                .reanalysisStatus(interview.getReanalysisStatus())
                .build();
    }

    /**
     * 根据处理步骤计算进度百分比
     */
    private int calculateProgress(Integer status, Integer step) {
        if (status == null || step == null) return 0;

        // 已完成或失败
        if (status == 1) return 100; // COMPLETED
        if (status == 2) return 100; // FAILED
        if (status == 3) return 100; // CANCELLED

        // 处理中，根据步骤计算
        return switch (step) {
            case 0 -> 0;   // 未开始
            case 1 -> 25;  // 语音转文字
            case 2 -> 50;  // 问题识别
            case 3 -> 75;  // 逐题评分
            case 4 -> 90;  // 整体评分（接近完成）
            default -> 0;
        };
    }

    /**
     * 获取处理步骤名称
     */
    private String getStepName(Integer step) {
        if (step == null) return "未开始";
        return switch (step) {
            case 0 -> "未开始";
            case 1 -> "DashScope ASR转写与说话人识别";
            case 2 -> "标准答案生成与逐项比对";
            case 3 -> "服务端计分与结果保存";
            case 4 -> "整体评分与总结";
            default -> "未知步骤";
        };
    }

    /**
     * 仅重试失败或已取消的面试，并生成新令牌及当前默认模型快照。
     *
     * <p>存在已保存的句子级转写时从问答阶段继续；已完成面试应使用独立的重新分析入口。</p>
     */
    @Override
    @Transactional
    public void retry(Long id, Long userId) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (!interview.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(),
                    ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        }
        Interview active = interviewMapper.selectActiveForUpdate(userId);
        if (active != null && !active.getId().equals(id)) {
            throw new BusinessException(ErrorCode.INTERVIEW_PROCESSING.getCode(),
                    "当前已有其他面试正在处理中");
        }
        if (!Set.of(InterviewStatus.FAILED.getCode(), InterviewStatus.CANCELLED.getCode())
                .contains(interview.getStatus())) {
            throw badRequest("只有失败或已取消的面试可以重试");
        }

        // 记录原状态用于日志
        String previousStatus = InterviewStatus.fromCode(interview.getStatus()).getDescription();

        String token = UUID.randomUUID().toString();
        // 由数据库条件更新争抢执行权，不能依赖前面的读取结果判断是否能启动。
        if (interviewMapper.claimTask(id, token, LocalDateTime.now().plusMinutes(5)) == 0) {
            throw new BusinessException(ErrorCode.INTERVIEW_PROCESSING.getCode(),
                    ErrorCode.INTERVIEW_PROCESSING.getMessage());
        }
        // 转写已完整落库时从问答阶段继续，否则从头开始。
        interview.setStatus(InterviewStatus.PROCESSING.getCode());
        interview.setProcessingToken(token);
        interview.setLeaseExpiresAt(LocalDateTime.now().plusMinutes(5));
        interview.setHeartbeatAt(LocalDateTime.now());
        interview.setProcessingStep(interview.getTranscriptSegments() == null ? 0 : 1);
        interview.setLastErrorCode(null);
        interview.setAsrConfigSnapshot(aiClientFactory.snapshotDefault(ConfigType.ASR));
        interview.setLlmConfigSnapshot(aiClientFactory.snapshotDefault(ConfigType.LLM));
        interview.setErrorMessage(null);
        interviewMapper.updateById(interview);

        submitAfterCommit(id, token);

        log.info("重新处理面试: id={}, 之前状态={}", id, previousStatus);
    }

    @Override
    @Transactional
    public void cancel(Long id, Long userId) {
        cancelInternal(id, userId, false);
    }

    @Override
    @Transactional
    public void cancelByAdmin(Long id, Long ownerUserId) {
        cancelInternal(id, ownerUserId, true);
    }

    /**
     * 取消任务时清除令牌和租约，保留已落库阶段数据供后续重试使用。
     */
    private void cancelInternal(Long id, Long userId, boolean byAdmin) {
        Interview interview = ownedInterview(id, userId);
        if (!Integer.valueOf(InterviewStatus.PROCESSING.getCode()).equals(interview.getStatus())) {
            throw badRequest("只有处理中的面试可以取消");
        }
        interview.setStatus(InterviewStatus.CANCELLED.getCode());
        // 清空令牌使仍在等待模型响应的旧线程在后续所有权检查时停止。
        interview.setProcessingToken(null);
        interview.setLeaseExpiresAt(null);
        interview.setHeartbeatAt(LocalDateTime.now());
        interview.setLastErrorCode(byAdmin ? "CANCELLED_BY_ADMIN" : "CANCELLED_BY_USER");
        interview.setErrorMessage(byAdmin ? "管理员已取消处理" : "用户已取消处理");
        interviewMapper.updateById(interview);
    }

    /**
     * 仅对已完成面试重新识别问答与评分，复用转写而不再次调用 ASR。
     */
    @Override
    @Transactional
    public void reanalyze(Long id, Long userId) {
        Interview interview = ownedInterview(id, userId);
        if (!Integer.valueOf(InterviewStatus.COMPLETED.getCode()).equals(interview.getStatus())) {
            throw badRequest("只有已完成面试可以重新分析");
        }
        startReanalysis(interview);
    }

    @Override
    @Transactional
    public void updateTitle(Long id, Long userId, String title) {
        Interview interview = ownedInterview(id, userId);
        if (title == null || title.isBlank() || title.trim().length() > 200) {
            throw badRequest("标题不能为空且不能超过200个字符");
        }
        interview.setTitle(title.trim());
        interviewMapper.updateById(interview);
    }

    @Override
    public List<InterviewListResponse> recycleBin(Long userId) {
        return interviewMapper.selectRecycleBin(userId).stream()
                .map(this::toInterviewListResponse)
                .toList();
    }

    /** 行锁保护编辑与评分提交；变更评分上下文时复用原转写重新分析，旧结果保留到成功替换。 */
    @Override
    @Transactional
    public boolean updateInformation(Long id, Long userId, InterviewInformationRequest request) {
        // 1. 编辑与评分提交使用同一条面试记录的行锁，避免保存期间上下文被并发替换。
        Interview interview = interviewMapper.selectForUpdate(id);
        if (interview == null) throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        if (!userId.equals(interview.getUserId())) throw new BusinessException(
                ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(), ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        if (Integer.valueOf(InterviewStatus.PROCESSING.getCode()).equals(interview.getStatus())) {
            throw badRequest("面试正在处理中，请完成或取消后再编辑");
        }
        // 2. 规范化必填字段并校验类型，禁止处理中任务同时变更分析材料。
        String position = trimToNull(request.getPositionTitle());
        String jd = trimToNull(request.getJdText());
        if (position == null || jd == null || request.getInterviewType() == null
                || !INTERVIEW_TYPES.contains(request.getInterviewType())) {
            throw badRequest("岗位、JD不能为空，且面试类型必须合法");
        }
        String industry = trimToNull(request.getIndustry());
        // 整场面试类型用于分类展示，不传入评分模型；实际题型由问答识别生成。
        // 3. 仅岗位或 JD 改变才触发重评，其余信息修改只保存，不产生额外模型调用。
        boolean contextChanged = !java.util.Objects.equals(position, interview.getPositionTitle())
                || !java.util.Objects.equals(jd, interview.getJdText());
        interview.setTitle(defaultTitle(request.getTitle(), trimToNull(request.getCompanyName()), position));
        if (interview.getTitle().length() > 200) throw badRequest("标题不能超过200个字符，请填写较短的标题");
        interview.setCompanyName(trimToNull(request.getCompanyName()));
        interview.setPositionTitle(position);
        interview.setIndustry(industry);
        interview.setInterviewRound(trimToNull(request.getInterviewRound()));
        interview.setInterviewAt(request.getInterviewAt());
        interview.setInterviewType(request.getInterviewType());
        interview.setJdText(jd);
        // 4. 显式 SET 允许用户清空选填字段，避免 updateById 的忽略 null 策略保留旧值。
        interviewMapper.update(null, new LambdaUpdateWrapper<Interview>().eq(Interview::getId, id)
                .set(Interview::getTitle, interview.getTitle()).set(Interview::getCompanyName, interview.getCompanyName())
                .set(Interview::getPositionTitle, position).set(Interview::getIndustry, industry)
                .set(Interview::getInterviewRound, interview.getInterviewRound())
                .set(Interview::getInterviewAt, interview.getInterviewAt())
                .set(Interview::getInterviewType, interview.getInterviewType()).set(Interview::getJdText, jd));
        // 5. 已有完整转写才提交重评，否则仅保存信息，后续由任务重试补齐转写。
        boolean reanalyze = contextChanged && interview.getTranscriptSegments() != null
                && !interview.getTranscriptSegments().isBlank();
        if (reanalyze) startReanalysis(interview);
        return reanalyze;
    }

    /**
     * 校验所有权及七天恢复期限后恢复原记录；无需重跑模型。
     */
    @Override
    @Transactional
    public void restore(Long id, Long userId) {
        Interview deleted = interviewMapper.selectDeletedById(id);
        if (deleted == null || !userId.equals(deleted.getUserId())) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(),
                    ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (deleted.getPurgedAt() != null || deleted.getPurgeAfter() == null
                || !deleted.getPurgeAfter().isAfter(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.INTERVIEW_RESTORE_EXPIRED.getCode(),
                    ErrorCode.INTERVIEW_RESTORE_EXPIRED.getMessage());
        }
        if (interviewMapper.restore(id, userId) == 0) {
            throw new BusinessException(ErrorCode.INTERVIEW_RESTORE_EXPIRED.getCode(),
                    ErrorCode.INTERVIEW_RESTORE_EXPIRED.getMessage());
        }
        log.info("恢复面试记录: id={}, userId={}", id, userId);
    }

    /**
     * 校验说话人映射后更新角色并发起重评；保留转写文字和时间戳。
     */
    @Override
    @Transactional
    public void updateSpeakerRoles(Long id, Long userId, SpeakerRoleMappingRequest request) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(), ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (!userId.equals(interview.getUserId())) {
            throw new BusinessException(ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(), ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        }
        Interview active = interviewMapper.selectActiveForUpdate(userId);
        if (active != null) {
            throw new BusinessException(ErrorCode.INTERVIEW_PROCESSING.getCode(), ErrorCode.INTERVIEW_PROCESSING.getMessage());
        }
        try {
            JsonNode parsed = objectMapper.readTree(interview.getTranscriptSegments());
            if (!(parsed instanceof ArrayNode segments) || segments.isEmpty()) {
                throw new BusinessException(ErrorCode.INVALID_SPEAKER_MAPPING.getCode(), "当前面试没有可校正的说话人转写");
            }
            Map<String, String> roles = new HashMap<>();
            for (SpeakerRoleMappingRequest.Mapping mapping : request.getMappings()) {
                String role = mapping.getRole().trim().toUpperCase();
                if (!Set.of("INTERVIEWER", "CANDIDATE").contains(role)
                        || roles.put(mapping.getSpeakerId(), role) != null) {
                    throw new BusinessException(ErrorCode.INVALID_SPEAKER_MAPPING.getCode(),
                            "speakerId不能重复，role只能是INTERVIEWER或CANDIDATE");
                }
            }
            long candidates = roles.values().stream().filter("CANDIDATE"::equals).count();
            long interviewers = roles.values().stream().filter("INTERVIEWER"::equals).count();
            if (candidates != 1 || interviewers < 1) {
                throw new BusinessException(ErrorCode.INVALID_SPEAKER_MAPPING.getCode(),
                        "必须指定一名候选人和至少一名面试官");
            }
            // 映射必须引用本场实际存在的说话人，防止无效编号污染后续问答识别。
            Set<String> actualSpeakers = new HashSet<>();
            for (JsonNode segment : segments) {
                if (segment.path("speakerId").isTextual()) actualSpeakers.add(segment.path("speakerId").asText());
            }
            if (!actualSpeakers.containsAll(roles.keySet())) {
                throw new BusinessException(ErrorCode.INVALID_SPEAKER_MAPPING.getCode(), "映射包含转写中不存在的speakerId");
            }

            // 只替换角色标签并重建展示文本，保留每句原文、speakerId 和时间戳。
            StringBuilder readable = new StringBuilder();
            for (JsonNode segment : segments) {
                if (!(segment instanceof ObjectNode object)) continue;
                String speakerId = segment.path("speakerId").asText();
                String role = roles.getOrDefault(speakerId, "UNKNOWN");
                object.put("speakerRole", role);
                if (readable.length() > 0) readable.append('\n');
                String label = "INTERVIEWER".equals(role) ? "面试官"
                        : "CANDIDATE".equals(role) ? "候选人" : "说话人 " + speakerId;
                readable.append('[').append(label).append("] ").append(segment.path("text").asText());
            }
            String token = UUID.randomUUID().toString();
            interview.setTranscriptSegments(objectMapper.writeValueAsString(segments));
            interview.setDialogueTurns(objectMapper.writeValueAsString(DialogueTurnAssembler.assemble(
                    objectMapper.convertValue(segments,
                            new com.fasterxml.jackson.core.type.TypeReference<List<AsrSentence>>() { }))));
            interview.setTranscriptText(readable.toString());
            interview.setStatus(InterviewStatus.PROCESSING.getCode());
            interview.setProcessingStep(1);
            interview.setProcessingToken(token);
            interview.setHeartbeatAt(LocalDateTime.now());
            interview.setLeaseExpiresAt(LocalDateTime.now().plusMinutes(5));
            interview.setReanalysisStatus("PROCESSING");
            interview.setReanalysisError(null);
            interview.setLlmConfigSnapshot(aiClientFactory.snapshotDefault(ConfigType.LLM));
            interviewMapper.updateById(interview);
            submitReanalysisAfterCommit(id, token);
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INVALID_SPEAKER_MAPPING.getCode(), "转写数据损坏，无法校正说话人");
        }
    }

    /**
     * 事务提交后投递重评任务；队列拒绝时记录重评失败并按已有评分决定回退状态。
     */
    private void submitReanalysisAfterCommit(Long interviewId, String token) {
        Runnable submit = () -> {
            try {
                interviewAsyncService.reanalyzeInterview(interviewId, token);
            } catch (RuntimeException e) {
                Interview current = interviewMapper.selectById(interviewId);
                // 队列拒绝时保留已有评分；同时核对令牌，避免覆盖后续新一轮任务状态。
                if (current != null && token.equals(current.getProcessingToken())) {
                    current.setStatus(current.getOverallScore() == null
                            ? InterviewStatus.FAILED.getCode() : InterviewStatus.COMPLETED.getCode());
                    current.setReanalysisStatus("FAILED");
                    current.setReanalysisError("系统任务队列繁忙，请稍后重试");
                    current.setProcessingToken(null);
                    current.setLeaseExpiresAt(null);
                    interviewMapper.updateById(current);
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { submit.run(); }
            });
        } else {
            submit.run();
        }
    }

    // ==================== 私有方法 ====================

    /**
     * 将 Interview 实体转换为 InterviewListResponse
     *
     * @param interview 面试实体
     * @return 面试列表响应
     */
    private InterviewListResponse toInterviewListResponse(Interview interview) {
        return InterviewListResponse.builder()
                .id(interview.getId())
                .title(interview.getTitle())
                .companyName(interview.getCompanyName())
                .positionTitle(interview.getPositionTitle())
                .industry(interview.getIndustry())
                .interviewType(interview.getInterviewType())
                .status(interview.getStatus())
                .overallScore(interview.getOverallScore())
                .audioDuration(interview.getAudioDuration())
                .createdAt(interview.getCreatedAt())
                .build();
    }

    /**
     * 将 Interview 实体和问题列表转换为 InterviewDetailResponse
     *
     * @param interview 面试实体
     * @param questions 问题列表
     * @return 面试详情响应
     */
    private InterviewDetailResponse toInterviewDetailResponse(Interview interview,
                                                              List<InterviewQuestion> questions,
                                                              List<InterviewQuestion> archivedQuestions) {
        List<InterviewDetailResponse.QuestionResponse> questionResponses = questions.stream()
                .map(this::toQuestionResponse)
                .collect(Collectors.toList());
        List<InterviewDetailResponse.QuestionResponse> archivedResponses = archivedQuestions.stream()
                .map(this::toQuestionResponse).collect(Collectors.toList());

        return InterviewDetailResponse.builder()
                .id(interview.getId())
                .title(interview.getTitle())
                .companyName(interview.getCompanyName())
                .positionTitle(interview.getPositionTitle())
                .interviewRound(interview.getInterviewRound())
                .interviewAt(interview.getInterviewAt())
                .jdText(interview.getJdText())
                .resumeText(interview.getResumeText())
                .deletedAt(interview.getDeletedAt())
                .purgeAfter(interview.getPurgeAfter())
                .industry(interview.getIndustry())
                .interviewType(interview.getInterviewType())
                .status(interview.getStatus())
                .processingStep(interview.getProcessingStep())
                .lastErrorCode(interview.getLastErrorCode())
                .errorMessage(interview.getErrorMessage())
                .reanalysisStatus(interview.getReanalysisStatus())
                .reanalysisError(interview.getReanalysisError())
                .resumeId(interview.getResumeId())
                .audioFilePath(interview.getAudioFilePath())
                .audioDuration(interview.getAudioDuration())
                .transcriptText(interview.getTranscriptText())
                .transcriptSegments(parseJson(interview.getTranscriptSegments(), "句子级转写"))
                .dialogueTurns(dialogueTurns(interview))
                .overallScore(interview.getOverallScore())
                .dimensionContent(interview.getDimensionContent())
                .dimensionLogic(interview.getDimensionLogic())
                .dimensionExpression(interview.getDimensionExpression())
                .dimensionProfessional(interview.getDimensionProfessional())
                .dimensionCommunication(interview.getDimensionCommunication())
                .improvementSummary(interview.getImprovementSummary())
                .strengths(interview.getStrengths())
                .weaknesses(interview.getWeaknesses())
                .questions(questionResponses)
                .archivedQuestions(archivedResponses)
                .domainSummary(summarizeQuestions(questions, false))
                .difficultySummary(summarizeQuestions(questions, true))
                .createdAt(interview.getCreatedAt())
                .build();
    }

    private InterviewDetailResponse.QuestionResponse toQuestionResponse(InterviewQuestion q) {
        return InterviewDetailResponse.QuestionResponse.builder()
                        .id(q.getId())
                        .questionIndex(q.getQuestionIndex())
                        .questionText(q.getQuestionText())
                        .followUpTexts(parseJson(q.getFollowUpTexts(), "追问原文"))
                        .questionType(q.getQuestionType())
                        .domain(q.getDomain())
                        .knowledgePoints(parseJson(q.getKnowledgePoints(), "知识点"))
                        .questionCategory(q.getQuestionCategory())
                        .knowledgeDepth(q.getKnowledgeDepth())
                        .problemComplexity(q.getProblemComplexity())
                        .difficultyLevel(q.getDifficultyLevel())
                        .difficultyReason(q.getDifficultyReason())
                        .difficultyRuleVersion(q.getDifficultyRuleVersion())
                        .recognitionConfidence(q.getRecognitionConfidence())
                        .lowConfidenceReason(q.getLowConfidenceReason())
                        .includedInScore(Integer.valueOf(1).equals(q.getIncludedInScore()))
                        .questionSpeaker(q.getQuestionSpeaker())
                        .answerText(q.getAnswerText())
                        .answerSpeaker(q.getAnswerSpeaker())
                        .startTime(q.getStartTime())
                        .endTime(q.getEndTime())
                        .score(q.getScore())
                        .dimensionContent(q.getDimensionContent())
                        .dimensionLogic(q.getDimensionLogic())
                        .dimensionExpression(q.getDimensionExpression())
                        .dimensionProfessional(q.getDimensionProfessional())
                        .improvementTip(q.getImprovementTip())
                        .referenceAnswer(q.getReferenceAnswer())
                        .answerDifference(q.getAnswerDifference())
                        .answerEvidence(parseJson(q.getAnswerEvidence(), "回答证据"))
                        .criticalErrors(parseJson(q.getCriticalErrors(), "关键错误"))
                        .rubricDetail(parseRubricDetail(q.getRubricDetail()))
                .build();
    }

    /**
     * 将持久化的量表 JSON 转为响应字段；无法解析的历史数据不阻断详情读取。
     */
    private JsonNode parseRubricDetail(String value) {
        return parseJson(value, "评分量表");
    }

    /** 历史记录没有派生列时，直接从已保存的原始句子重建；不重新调用 ASR。 */
    private JsonNode dialogueTurns(Interview interview) {
        JsonNode saved = parseJson(interview.getDialogueTurns(), "说话人发言");
        if (saved != null) return saved;
        JsonNode segments = parseJson(interview.getTranscriptSegments(), "句子级转写");
        if (segments == null || !segments.isArray()) return objectMapper.createArrayNode();
        try {
            List<AsrSentence> sentences = objectMapper.convertValue(segments,
                    new com.fasterxml.jackson.core.type.TypeReference<List<AsrSentence>>() { });
            return objectMapper.valueToTree(DialogueTurnAssembler.assemble(sentences));
        } catch (IllegalArgumentException e) {
            log.warn("历史转写无法重建说话人发言: interviewId={}", interview.getId(), e);
            return objectMapper.createArrayNode();
        }
    }

    /** 只统计当前有效且有可靠评分的问题；同时返回样本量，避免单题均分被误作稳定能力结论。 */
    private JsonNode summarizeQuestions(List<InterviewQuestion> questions, boolean byDifficulty) {
        Map<String, int[]> totals = new java.util.TreeMap<>();
        for (InterviewQuestion question : questions) {
            // 证据不足的问题可展示但不进入能力统计，避免将未能评价误解为低分。
            if (!Integer.valueOf(1).equals(question.getIncludedInScore()) || question.getScore() == null) continue;
            String key = byDifficulty ? question.getDifficultyLevel() : question.getDomain();
            if (key == null || key.isBlank()) continue;
            if (!byDifficulty && "NON_TECHNICAL".equals(key)) continue;
            int[] values = totals.computeIfAbsent(key, ignored -> new int[2]);
            values[0]++;
            values[1] += question.getScore();
        }
        ObjectNode result = objectMapper.createObjectNode();
        totals.forEach((key, values) -> result.set(key, objectMapper.createObjectNode()
                .put("questionCount", values[0])
                .put("averageScore", (int) Math.round((double) values[1] / values[0]))
                .put("insufficientSample", values[0] < 2)));
        return result;
    }

    private Interview ownedInterview(Long id, Long userId) {
        Interview interview = interviewMapper.selectById(id);
        if (interview == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_FOUND.getCode(), ErrorCode.INTERVIEW_NOT_FOUND.getMessage());
        }
        if (!userId.equals(interview.getUserId())) {
            throw new BusinessException(ErrorCode.INTERVIEW_ACCESS_DENIED.getCode(), ErrorCode.INTERVIEW_ACCESS_DENIED.getMessage());
        }
        return interview;
    }

    /**
     * 检查用户任务占用情况，生成新令牌并冻结当前默认 LLM 配置，随后提交重评任务。
     */
    private void startReanalysis(Interview interview) {
        Interview active = interviewMapper.selectActiveForUpdate(interview.getUserId());
        if (active != null) throw new BusinessException(ErrorCode.INTERVIEW_PROCESSING.getCode(), "当前已有其他面试正在处理中");
        String token = UUID.randomUUID().toString();
        interview.setStatus(InterviewStatus.PROCESSING.getCode());
        interview.setProcessingStep(1);
        interview.setProcessingToken(token);
        interview.setHeartbeatAt(LocalDateTime.now());
        interview.setLeaseExpiresAt(LocalDateTime.now().plusMinutes(5));
        interview.setReanalysisStatus("PROCESSING");
        interview.setReanalysisError(null);
        // 重评使用发起时的最新默认 LLM；原 ASR 转写和旧评分继续保留到重评成功。
        interview.setLlmConfigSnapshot(aiClientFactory.snapshotDefault(ConfigType.LLM));
        interviewMapper.updateById(interview);
        submitReanalysisAfterCommit(interview.getId(), token);
    }

    private BusinessException badRequest(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST.getCode(), message);
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private String defaultTitle(String title, String company, String position) {
        if (title != null && !title.isBlank()) return title.trim();
        String date = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
        return company == null ? position + "-" + date : company + "-" + position + "-" + date;
    }

    private JsonNode parseJson(String value, String description) {
        if (value == null || value.isBlank()) return null;
        try {
            return objectMapper.readTree(value);
        } catch (IOException e) {
            log.warn("{} JSON 解析失败，忽略异常明细", description, e);
            return null;
        }
    }
}
