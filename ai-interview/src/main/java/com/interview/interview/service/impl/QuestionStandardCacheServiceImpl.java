package com.interview.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.interview.ai.factory.AiClientFactory;
import com.interview.ai.service.ScoringService;
import com.interview.common.constant.ConfigType;
import com.interview.interview.entity.Interview;
import com.interview.interview.entity.QuestionStandardCache;
import com.interview.interview.mapper.QuestionStandardCacheMapper;
import com.interview.interview.service.QuestionStandardCacheService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** 技术题允许跨面试复用；个性化题严格限制到用户、面试和简历版本。 */
@Service
@RequiredArgsConstructor
public class QuestionStandardCacheServiceImpl implements QuestionStandardCacheService {
    private static final String PROMPT_VERSION = "rubric-v4";
    private static final Set<String> PERSONAL_TYPES = Set.of("PERSONAL", "PROJECT", "BEHAVIORAL");
    private final QuestionStandardCacheMapper cacheMapper;
    private final AiClientFactory aiClientFactory;
    private final ObjectMapper objectMapper;

    /**
     * 按模型、配置和提示词版本筛选标准；个人题额外限定当前用户、面试和简历版本。
     *
     * <p>这里只筛选可候选缓存，岗位、JD 与简历正文摘要仍由评分服务再次核对。</p>
     */
    @Override
    public List<ScoringService.SavedRubric> load(Interview interview) {
        // 1. 从任务快照读取模型版本，不能用管理员当前默认模型匹配正在执行的任务缓存。
        AiClientFactory.SnapshotMetadata model = aiClientFactory.snapshotMetadata(interview.getLlmConfigSnapshot(), ConfigType.LLM);
        // 2. 通用题允许复用，个人题必须同时匹配用户、面试和简历版本，防止跨用户泄露。
        LambdaQueryWrapper<QuestionStandardCache> query = new LambdaQueryWrapper<QuestionStandardCache>()
                .eq(QuestionStandardCache::getProvider, model.provider())
                .eq(QuestionStandardCache::getModelName, model.modelName())
                .eq(QuestionStandardCache::getConfigVersion, model.version())
                .eq(QuestionStandardCache::getPromptVersion, PROMPT_VERSION)
                .and(w -> w.eq(QuestionStandardCache::getScopeType, "GENERIC")
                        .or(personal -> personal.eq(QuestionStandardCache::getScopeType, "PERSONAL")
                                .eq(QuestionStandardCache::getUserId, interview.getUserId())
                                .eq(QuestionStandardCache::getInterviewId, interview.getId())
                                .eq(QuestionStandardCache::getResumeId, interview.getResumeId())));
        return cacheMapper.selectList(query).stream()
                .map(value -> new ScoringService.SavedRubric(value.getQuestionText(), value.getReferenceAnswer(), value.getRubricDetail()))
                .toList();
    }

    /**
     * 缓存参考答案与评分标准，排除候选人的回答证据、错误和评分。
     *
     * <p>带连续追问的题目暂不缓存；个性化题将用户、面试和简历 ID 纳入缓存键。</p>
     */
    @Override
    public void save(Interview interview, String scoreResultJson) {
        try {
            AiClientFactory.SnapshotMetadata model = aiClientFactory.snapshotMetadata(interview.getLlmConfigSnapshot(), ConfigType.LLM);
            JsonNode questions = objectMapper.readTree(scoreResultJson).path("questions");
            if (!questions.isArray()) return;
            // 1. 只缓存完整参考标准；带追问的问题链不以主问题的缓存键简单复用。
            for (JsonNode question : questions) {
                if (!question.path("followUpTexts").isEmpty()) continue;
                String reference = question.path("referenceAnswer").asText("");
                JsonNode rubric = question.path("rubricDetail");
                if (reference.isBlank() || !rubric.isObject()) continue;
                String type = question.path("questionType").asText("OBJECTIVE");
                boolean personal = PERSONAL_TYPES.contains(type);
                String normalizedQuestion = normalize(question.path("questionText").asText());
                // 2. 将岗位、JD、模型和提示词版本纳入键；个人题额外隔离用户及简历版本。
                String context = normalizedQuestion + '|' + normalize(interview.getPositionTitle()) + '|'
                        + normalize(interview.getIndustry()) + '|'
                        + sha256(interview.getJdText() == null ? "" : interview.getJdText())
                        + '|' + model.provider() + '|' + model.modelName()
                        + '|' + model.version() + '|' + PROMPT_VERSION
                        + (personal ? '|' + interview.getUserId() + '|' + interview.getId() + '|' + interview.getResumeId() : "");
                String key = sha256(context);
                if (cacheMapper.selectCount(new LambdaQueryWrapper<QuestionStandardCache>()
                        .eq(QuestionStandardCache::getCacheKey, key)) > 0) continue;
                QuestionStandardCache value = new QuestionStandardCache();
                value.setCacheKey(key); value.setScopeType(personal ? "PERSONAL" : "GENERIC");
                value.setQuestionText(question.path("questionText").asText()); value.setContextDigest(sha256(context));
                if (personal) { value.setUserId(interview.getUserId()); value.setInterviewId(interview.getId()); value.setResumeId(interview.getResumeId()); }
                value.setProvider(model.provider()); value.setModelName(model.modelName()); value.setConfigVersion(model.version());
                value.setPromptVersion(PROMPT_VERSION); value.setReferenceAnswer(reference);
                // 通用缓存可跨用户复用，只保存标准，不复制当前候选人的证据与错误。
                // 3. 逐项重建标准字段，排除本轮回答、得分、错误与证据，避免混入公共缓存。
                ObjectNode standard = objectMapper.createObjectNode();
                standard.put("version", PROMPT_VERSION);
                for (String field : List.of("domain", "questionCategory", "difficultyReason")) {
                    standard.put(field, rubric.path(field).asText());
                }
                standard.set("knowledgePoints", rubric.path("knowledgePoints").deepCopy());
                standard.put("knowledgeDepth", rubric.path("knowledgeDepth").asInt());
                standard.put("problemComplexity", rubric.path("problemComplexity").asInt());
                standard.set("context", rubric.path("context").deepCopy());
                standard.set("keyPoints", rubric.path("keyPoints").deepCopy());
                ArrayNode items = standard.putArray("items");
                for (JsonNode item : rubric.path("items")) {
                    items.add(objectMapper.createObjectNode()
                            .put("id", item.path("id").asText())
                            .put("dimension", item.path("dimension").asText())
                            .put("title", item.path("title").asText())
                            .put("weight", item.path("weight").asInt())
                            .put("fullCreditCriteria", item.path("fullCreditCriteria").asText()));
                }
                value.setRubricDetail(objectMapper.writeValueAsString(standard)); cacheMapper.insert(value);
            }
        } catch (Exception e) {
            throw new IllegalStateException("标准答案缓存保存失败", e);
        }
    }

    private String normalize(String value) { return value == null ? "" : value.toLowerCase().replaceAll("[\\p{P}\\p{Z}\\s]+", ""); }
    private String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
