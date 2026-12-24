package com.interview.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.interview.common.constant.ErrorCode;
import com.interview.common.constant.ScoringWeights;
import com.interview.common.exception.BusinessException;
import com.interview.interview.entity.Interview;
import com.interview.interview.entity.InterviewQuestion;
import com.interview.ai.dto.AsrSentence;
import com.interview.ai.service.impl.DialogueTurnAssembler;
import com.interview.interview.mapper.InterviewMapper;
import com.interview.interview.mapper.InterviewQuestionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 评分结果解析器
 * <p>
 * 将 LLM 返回的 JSON 评分结果解析并持久化到数据库。
 * 提取为独立 Service 以确保 @Transactional 生效。
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScoreResultParser {

    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 解析评分 JSON 并在事务中保存整场分数及问题明细。
     *
     * <p>总分由后端按维度权重计算；匹配旧问题时保留 ID，未匹配问题归档，避免私人笔记失去关联。</p>
     *
     * @param interview 要更新的面试实体
     * @param scoreResultJson 已通过评分服务校验的结构化结果
     * @return 可参与计分的问题数量
     */
    @Transactional
    public int parseAndSave(Interview interview, String scoreResultJson) {
        return parseAndSave(interview, scoreResultJson, interview.getProcessingToken());
    }

    /** 在同一事务内校验任务令牌并原子替换当前评分结果。 */
    @Transactional
    public int parseAndSave(Interview interview, String scoreResultJson, String processingToken) {
        try {
            // 1. 将令牌校验和整批结果写入置于同一行锁事务中，阻止旧任务提交过期结果。
            Interview locked = interviewMapper.selectForUpdate(interview.getId());
            if (locked == null || processingToken == null || !processingToken.equals(locked.getProcessingToken())) {
                throw new IllegalStateException("面试任务令牌已失效");
            }
            JsonNode root = objectMapper.readTree(scoreResultJson);
            JsonNode questionsNode = root.path("questions");
            int scorableQuestionCount = root.has("scorableQuestionCount")
                    ? root.path("scorableQuestionCount").asInt(0)
                    : inferLegacyScorableCount(questionsNode);

            // 2. 提取已校验维度分，可计分题数为零时不生成整场评分。
            Integer dimensionContent = getInt(root, "dimensionContent");
            Integer dimensionLogic = getInt(root, "dimensionLogic");
            Integer dimensionExpression = getInt(root, "dimensionExpression");
            Integer dimensionProfessional = getInt(root, "dimensionProfessional");
            Integer dimensionCommunication = getInt(root, "dimensionCommunication");

            if (scorableQuestionCount > 0) {
                // 不直接信任模型返回的总分，按后端固定维度权重重新汇总。
                int weightedOverallScore = ScoringWeights.calculateOverallScore(
                        dimensionContent, dimensionLogic, dimensionExpression,
                        dimensionProfessional, dimensionCommunication);
                interview.setOverallScore(weightedOverallScore);
                interview.setDimensionContent(dimensionContent);
                interview.setDimensionLogic(dimensionLogic);
                interview.setDimensionExpression(dimensionExpression);
                interview.setDimensionProfessional(dimensionProfessional);
                interview.setDimensionCommunication(dimensionCommunication);
            } else {
                interview.setOverallScore(null);
                interview.setDimensionContent(null);
                interview.setDimensionLogic(null);
                interview.setDimensionExpression(null);
                interview.setDimensionProfessional(null);
                interview.setDimensionCommunication(null);
            }
            interview.setImprovementSummary(getText(root, "improvementSummary"));
            interview.setStrengths(getText(root, "strengths"));
            interview.setWeaknesses(getText(root, "weaknesses"));
            applySpeakerRoles(interview, questionsNode);
            interviewMapper.updateById(interview);

            // 3. 读取当前有效问题作为匹配候选，记录已复用 ID，防止多道新题写入同一旧记录。
            List<InterviewQuestion> oldQuestions = questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                    .eq(InterviewQuestion::getInterviewId, interview.getId())
                    .and(w -> w.eq(InterviewQuestion::getIsActive, 1).or().isNull(InterviewQuestion::getIsActive))
                    .orderByAsc(InterviewQuestion::getQuestionIndex));
            Set<Long> retainedIds = new HashSet<>();

            // 4. 将每题的原文、证据、难度和评分明细映射为持久化字段，再决定更新或新增。
            if (questionsNode.isArray()) {
                for (JsonNode qNode : questionsNode) {
                    InterviewQuestion question = new InterviewQuestion();
                    question.setInterviewId(interview.getId());
                    question.setQuestionIndex(getInt(qNode, "questionIndex"));
                    question.setQuestionText(getText(qNode, "questionText"));
                    question.setFollowUpTexts(jsonArray(qNode, "followUpTexts"));
                    question.setQuestionType(getText(qNode, "questionType"));
                    question.setDomain(getText(qNode, "domain"));
                    question.setKnowledgePoints(jsonArray(qNode, "knowledgePoints"));
                    question.setQuestionCategory(getText(qNode, "questionCategory"));
                    question.setKnowledgeDepth(getInt(qNode, "knowledgeDepth"));
                    question.setProblemComplexity(getInt(qNode, "problemComplexity"));
                    question.setDifficultyLevel(getText(qNode, "difficultyLevel"));
                    question.setDifficultyReason(getText(qNode, "difficultyReason"));
                    question.setDifficultyRuleVersion(getText(qNode, "difficultyRuleVersion"));
                    question.setRecognitionConfidence(getText(qNode, "recognitionConfidence"));
                    question.setLowConfidenceReason(getText(qNode, "lowConfidenceReason"));
                    boolean includedInScore = qNode.has("includedInScore")
                            ? qNode.path("includedInScore").asBoolean(false) : true;
                    question.setIncludedInScore(includedInScore ? 1 : 0);
                    question.setQuestionSpeaker(getText(qNode, "questionSpeaker"));
                    question.setAnswerText(getText(qNode, "answerText"));
                    question.setAnswerSpeaker(getText(qNode, "answerSpeaker"));
                    question.setStartTime(getInt(qNode, "startTime"));
                    question.setEndTime(getInt(qNode, "endTime"));
                    question.setScore(getInt(qNode, "score"));
                    question.setDimensionContent(getInt(qNode, "dimensionContent"));
                    question.setDimensionLogic(getInt(qNode, "dimensionLogic"));
                    question.setDimensionExpression(getInt(qNode, "dimensionExpression"));
                    question.setDimensionProfessional(getInt(qNode, "dimensionProfessional"));
                    question.setImprovementTip(getText(qNode, "improvementTip"));
                    question.setReferenceAnswer(getText(qNode, "referenceAnswer"));
                    question.setAnswerDifference(getText(qNode, "answerDifference"));
                    question.setAnswerEvidence(jsonArray(qNode, "answerEvidence"));
                    question.setCriticalErrors(jsonArray(qNode, "criticalErrors"));
                    // 历史模型缺少独立差距字段时，从缺失点和错误点生成，避免复用改进建议混淆含义。
                    if (question.getAnswerDifference() == null || question.getAnswerDifference().isBlank()) {
                        question.setAnswerDifference(deriveAnswerDifference(qNode));
                    }
                    JsonNode rubricDetail = qNode.path("rubricDetail");
                    if (!rubricDetail.isMissingNode() && !rubricDetail.isNull()) {
                        if (!rubricDetail.isObject()) {
                            throw new IllegalArgumentException("rubricDetail 必须是 JSON 对象");
                        }
                        question.setRubricDetail(objectMapper.writeValueAsString(rubricDetail));
                    }
                    String fingerprint = fingerprint(question);
                    question.setQuestionFingerprint(fingerprint);
                    question.setIsActive(1);
                    InterviewQuestion matched = findMatch(oldQuestions, question, retainedIds);
                    // 保留匹配问题的主键，使原问题笔记继续关联；不匹配的问题在后续归档。
                    if (matched != null) {
                        question.setId(matched.getId());
                        question.setCreatedAt(matched.getCreatedAt());
                        questionMapper.updateById(question);
                        retainedIds.add(matched.getId());
                    } else {
                        questionMapper.insert(question);
                        retainedIds.add(question.getId());
                    }
                }
            }
            // 5. 重评未再次识别出的旧问题仅归档，保留其主键及关联的用户笔记。
            for (InterviewQuestion old : oldQuestions) {
                if (!retainedIds.contains(old.getId())) {
                    old.setIsActive(0);
                    old.setArchivedAt(LocalDateTime.now());
                    questionMapper.updateById(old);
                }
            }
            log.info("评分结果解析完成: interviewId={}, 问题数={}",
                    interview.getId(), questionsNode.size());
            return scorableQuestionCount;
        } catch (Exception e) {
            log.error("解析评分结果失败", e);
            throw new BusinessException(ErrorCode.PROCESSING_FAILED.getCode(),
                    "评分结果解析失败: " + e.getMessage());
        }
    }

    /** 重评成功时在同一事务中替换评分并完成任务，避免半成品覆盖旧结果。 */
    @Transactional
    public int parseAndCompleteReanalysis(Interview interview, String scoreResultJson, String processingToken) {
        int count = parseAndSave(interview, scoreResultJson, processingToken);
        if (count <= 0) throw new BusinessException(ErrorCode.NO_SCORABLE_QUESTIONS.getCode(), ErrorCode.NO_SCORABLE_QUESTIONS.getMessage());
        // 完成标记也属于替换事务；条件更新失败时连同本轮问题和分数一起回滚。
        if (interviewMapper.completeReanalysis(interview.getId(), processingToken) == 0) {
            throw new IllegalStateException("面试任务令牌已失效，拒绝提交重评结果");
        }
        return count;
    }

    /**
     * 在尚未复用的旧问题中，按指纹或文本与相近时间范围匹配，优先选择开始时间最接近者。
     */
    private InterviewQuestion findMatch(List<InterviewQuestion> oldQuestions, InterviewQuestion current, Set<Long> used) {
        // 指纹不一致时允许同文本且时间相近的回退匹配，容忍识别边界的轻微漂移。
        return oldQuestions.stream().filter(old -> !used.contains(old.getId()))
                .filter(old -> fingerprint(old).equals(current.getQuestionFingerprint())
                        || (normalize(old.getQuestionText()).equals(normalize(current.getQuestionText()))
                        && rangesOverlap(old, current)))
                .min(Comparator.comparingInt(old -> distance(old.getStartTime(), current.getStartTime())))
                .orElse(null);
    }

    private boolean rangesOverlap(InterviewQuestion left, InterviewQuestion right) {
        if (left.getStartTime() == null || left.getEndTime() == null || right.getStartTime() == null || right.getEndTime() == null) return false;
        return left.getStartTime() <= right.getEndTime() + 5 && right.getStartTime() <= left.getEndTime() + 5;
    }

    private int distance(Integer a, Integer b) { return a == null || b == null ? Integer.MAX_VALUE : Math.abs(a - b); }

    /**
     * 对规范化题目与五秒时间桶计算摘要，降低 ASR 时间轻微变化对问题 ID 稳定性的影响。
     */
    private String fingerprint(InterviewQuestion question) {
        int startBucket = question.getStartTime() == null ? -1 : question.getStartTime() / 5;
        int endBucket = question.getEndTime() == null ? -1 : question.getEndTime() / 5;
        String source = normalize(question.getQuestionText()) + '|' + startBucket + '|' + endBucket;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("无法生成问题指纹", e);
        }
    }

    private String normalize(String text) {
        return text == null ? "" : text.toLowerCase().replaceAll("[\\p{P}\\p{Z}\\s]+", "").trim();
    }

    private String deriveAnswerDifference(JsonNode question) {
        List<String> parts = new ArrayList<>();
        appendTextArray(parts, question.path("missingPoints"), "缺失：");
        appendTextArray(parts, question.path("incorrectPoints"), "错误：");
        return parts.isEmpty() ? "未提供可验证的答案差距" : String.join("；", parts);
    }

    private void appendTextArray(List<String> target, JsonNode values, String prefix) {
        if (!values.isArray()) return;
        List<String> items = new ArrayList<>();
        values.forEach(value -> { if (value.isTextual() && !value.asText().isBlank()) items.add(value.asText().trim()); });
        if (!items.isEmpty()) target.add(prefix + String.join("、", items));
    }

    /** 兼容改造前没有可计分标记的历史评分结果；旧问题默认都参与评分。 */
    private int inferLegacyScorableCount(JsonNode questionsNode) {
        if (!questionsNode.isArray()) return 0;
        int count = 0;
        for (JsonNode question : questionsNode) {
            if (!question.has("includedInScore") || question.path("includedInScore").asBoolean(false)) {
                count++;
            }
        }
        return count;
    }

    /** 读取可选文本字段；缺失和 JSON null 都映射为 {@code null}。 */
    private String getText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        return value.asText(null);
    }

    private String jsonArray(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        if (!value.isArray()) throw new IllegalArgumentException(field + " 必须是 JSON 数组");
        return value.toString();
    }

    /** 读取可选整数，异常格式不抛出解析器底层异常，交由后续业务字段校验处理。 */
    private Integer getInt(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        try {
            return value.asInt();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 根据问答识别结果建立 {@code speakerId -> 业务角色} 的整场映射，并同步更新可读转写文本。
     *
     * <p>DashScope ASR 提供的是匿名说话人编号，不直接知道业务角色。此处对每个问答对投票：提问者
     * 计为面试官，回答者计为候选人；两人场景中若仅一人已确定，可补全另一人的相反角色。票数
     * 相同或多人无法确认时保留 UNKNOWN，避免错误标签污染复盘结果。</p>
     */
    private void applySpeakerRoles(Interview interview, JsonNode questionsNode) throws Exception {
        if (interview.getTranscriptSegments() == null || interview.getTranscriptSegments().isBlank()
                || !questionsNode.isArray()) {
            return;
        }
        JsonNode parsedSegments = objectMapper.readTree(interview.getTranscriptSegments());
        if (!(parsedSegments instanceof ArrayNode segments)) {
            return;
        }

        // 低置信度问答不参与角色投票，避免一次误识别反转整场说话人的业务角色。
        Map<String, int[]> votes = new HashMap<>();
        for (JsonNode question : questionsNode) {
            if ("LOW".equals(question.path("recognitionConfidence").asText())) continue;
            addRoleVote(votes, getText(question, "questionSpeakerId"), true);
            addRoleVote(votes, getText(question, "answerSpeakerId"), false);
        }

        Set<String> allSpeakerIds = new HashSet<>();
        Map<String, String> existingRoles = new HashMap<>();
        for (JsonNode segment : segments) {
            String speakerId = getText(segment, "speakerId");
            if (speakerId != null) {
                allSpeakerIds.add(speakerId);
                String role = getText(segment, "speakerRole");
                if ("INTERVIEWER".equals(role) || "CANDIDATE".equals(role)) {
                    existingRoles.put(speakerId, role);
                }
            }
        }

        Map<String, String> roles = new HashMap<>();
        for (String speakerId : allSpeakerIds) {
            int[] counts = votes.getOrDefault(speakerId, new int[2]);
            if (counts[0] > counts[1]) {
                roles.put(speakerId, "INTERVIEWER");
            } else if (counts[1] > counts[0]) {
                roles.put(speakerId, "CANDIDATE");
            } else {
                roles.put(speakerId, existingRoles.getOrDefault(speakerId, "UNKNOWN"));
            }
        }
        // 仅两人且一方角色明确时补全另一方；双方均不明确时不按发言顺序猜测。
        completeTwoSpeakerMapping(roles);

        StringBuilder readableTranscript = new StringBuilder();
        for (JsonNode segment : segments) {
            if (!(segment instanceof ObjectNode objectSegment)) {
                continue;
            }
            String speakerId = getText(segment, "speakerId");
            String role = roles.getOrDefault(speakerId, "UNKNOWN");
            objectSegment.put("speakerRole", role);
            if (readableTranscript.length() > 0) {
                readableTranscript.append('\n');
            }
            readableTranscript.append('[').append(roleLabel(role, speakerId)).append("] ")
                    .append(getText(segment, "text"));
        }
        interview.setTranscriptSegments(objectMapper.writeValueAsString(segments));
        interview.setDialogueTurns(objectMapper.writeValueAsString(DialogueTurnAssembler.assemble(
                objectMapper.convertValue(segments, new com.fasterxml.jackson.core.type.TypeReference<List<AsrSentence>>() { }))));
        if (readableTranscript.length() > 0) {
            interview.setTranscriptText(readableTranscript.toString());
        }
    }

    /** 为一条问答证据累积说话人角色票数，忽略空或未识别的编号。 */
    private void addRoleVote(Map<String, int[]> votes, String speakerId, boolean interviewer) {
        if (speakerId == null || speakerId.isBlank() || "UNKNOWN".equals(speakerId)) {
            return;
        }
        int[] counts = votes.computeIfAbsent(speakerId, ignored -> new int[2]);
        counts[interviewer ? 0 : 1]++;
    }

    /** 仅在恰有两名说话人且一方角色已确定时，安全补全另一方角色。 */
    private void completeTwoSpeakerMapping(Map<String, String> roles) {
        if (roles.size() != 2) {
            return;
        }
        String knownId = roles.entrySet().stream()
                .filter(entry -> !"UNKNOWN".equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
        long knownCount = roles.values().stream().filter(role -> !"UNKNOWN".equals(role)).count();
        if (knownId == null || knownCount != 1) {
            return;
        }
        String oppositeRole = "INTERVIEWER".equals(roles.get(knownId)) ? "CANDIDATE" : "INTERVIEWER";
        roles.entrySet().stream()
                .filter(entry -> "UNKNOWN".equals(entry.getValue()))
                .findFirst()
                .ifPresent(entry -> entry.setValue(oppositeRole));
    }

    /** 将内部角色枚举转换为面向用户的转写标签。 */
    private String roleLabel(String role, String speakerId) {
        return switch (role) {
            case "INTERVIEWER" -> "面试官";
            case "CANDIDATE" -> "候选人";
            default -> "说话人 " + (speakerId == null ? "未知" : speakerId);
        };
    }
}
