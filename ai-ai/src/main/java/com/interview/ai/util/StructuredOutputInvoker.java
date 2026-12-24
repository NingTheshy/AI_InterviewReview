package com.interview.ai.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interview.ai.config.StructuredOutputProperties;
import com.interview.ai.service.LlmClient;
import com.interview.common.constant.ErrorCode;
import com.interview.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 结构化输出调用器
 * <p>
 * 封装 LLM 调用，提供受限的重试和 JSON 格式恢复功能。
 *
 * <p>恢复只处理 Markdown 包裹、尾逗号、控制字符和缺失闭合符等语法问题，不推断或补写业务字段；
 * 调用方仍须对解析后的 JSON 执行业务语义校验。</p>
 * </p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructuredOutputInvoker {

    private final StructuredOutputProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private static final String STRICT_JSON_INSTRUCTION =
            "\n\n【重要】请严格返回纯 JSON，不要包含 markdown 代码块(```json)、额外解释或注释。";

    /**
     * 带重试和受限格式恢复的 LLM 调用。
     *
     * <p>后续重试追加“纯 JSON”约束，避免改变原始业务提示。若本地恢复后可解析，仍由调用方
     * 负责校验字段、索引和取值范围。</p>
     *
     * @param client       LLM 客户端
     * @param prompt       用户提示
     * @param systemPrompt 系统提示
     * @param configId     配置 ID
     * @return 解析后的 JsonNode
     */
    public JsonNode invoke(LlmClient client, String prompt, String systemPrompt, Long configId) {
        // 1. 按配置限制调用次数，避免格式异常时无上限地重复请求模型。
        int maxAttempts = properties.getMaxRetryAttempts();
        String lastResponse = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String currentPrompt = prompt;
            if (attempt > 1 && properties.isRetryWithStrictInstruction()) {
                currentPrompt = prompt + STRICT_JSON_INSTRUCTION;
                log.info("LLM 调用重试: attempt={}/{}", attempt, maxAttempts);
            }

            // 2. 获取原始输出；重试仅追加格式约束，原业务提示与系统规则保持不变。
            String response = client.call(currentPrompt, systemPrompt, configId);

            // 清理响应
            if (properties.isEnableResponseCleanup()) {
                response = cleanJsonResponse(response);
            }

            // 尝试解析 JSON
            try {
                // 3. 优先直接解析清理后的 JSON，成功后交由评分阶段继续校验业务字段。
                JsonNode node = objectMapper.readTree(response);
                log.info("LLM 调用成功: attempt={}", attempt);
                return node;
            } catch (Exception e) {
                log.warn("JSON 解析失败: attempt={}, error={}", attempt, e.getMessage());
                lastResponse = response;

                // 尝试本地修复
                if (properties.isEnableJsonRepair()) {
                    // 4. 尝试本地语法修复以减少额外调用；不补造参考答案或评分业务字段。
                    String repaired = repairJson(response);
                    if (repaired != null) {
                        try {
                            JsonNode node = objectMapper.readTree(repaired);
                            log.info("JSON 修复成功: attempt={}", attempt);
                            return node;
                        } catch (Exception ex) {
                            log.warn("JSON 修复后仍解析失败: attempt={}", attempt);
                        }
                    }
                }
            }
        }

        log.error("LLM 调用失败，已重试 {} 次", maxAttempts);
        throw new BusinessException(ErrorCode.AI_MODEL_CALL_FAILED.getCode(),
                "AI 返回格式异常，请稍后重试");
    }

    /** 去除模型常见的 Markdown 包裹和 JSON 前后说明文字，不修改 JSON 内部语义。 */
    private String cleanJsonResponse(String response) {
        if (response == null) return null;

        String trimmed = response.trim();

        // 去除 markdown 代码块包裹
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceAll("^```(json)?\\s*", "").replaceAll("```\\s*$", "");
        }

        // 去除可能的前后缀文本（找到第一个 { 或 [ 和最后一个 } 或 ]）
        int firstBrace = trimmed.indexOf('{');
        int firstBracket = trimmed.indexOf('[');
        int start = -1;
        if (firstBrace >= 0 && firstBracket >= 0) {
            start = Math.min(firstBrace, firstBracket);
        } else if (firstBrace >= 0) {
            start = firstBrace;
        } else if (firstBracket >= 0) {
            start = firstBracket;
        }

        if (start > 0) {
            trimmed = trimmed.substring(start);
        }

        // 找到最后一个 } 或 ]
        int lastBrace = trimmed.lastIndexOf('}');
        int lastBracket = trimmed.lastIndexOf(']');
        int end = Math.max(lastBrace, lastBracket);

        if (end > 0 && end < trimmed.length() - 1) {
            trimmed = trimmed.substring(0, end + 1);
        }

        return trimmed.trim();
    }

    /**
     * 仅修复可机械判断的 JSON 语法缺陷。
     *
     * <p>不尝试猜测缺失字段或文本内容；无法安全修复时返回 {@code null} 以触发下一次模型调用。</p>
     */
    private String repairJson(String json) {
        if (json == null || json.isEmpty()) return null;

        try {
            String repaired = json;

            // 修复未转义的控制字符
            repaired = repaired.replaceAll("[\\x00-\\x1F]", " ");

            // 修复尾部逗号
            repaired = repaired.replaceAll(",\\s*([}\\]])", "$1");

            // 修复缺失的闭合括号
            int openBraces = countOccurrences(repaired, '{');
            int closeBraces = countOccurrences(repaired, '}');
            int openBrackets = countOccurrences(repaired, '[');
            int closeBrackets = countOccurrences(repaired, ']');

            while (closeBrackets < openBrackets) {
                repaired += "]";
                closeBrackets++;
            }
            while (closeBraces < openBraces) {
                repaired += "}";
                closeBraces++;
            }

            return repaired;
        } catch (Exception e) {
            return null;
        }
    }

    /** 统计括号字符数量，供语法闭合修复使用。 */
    private int countOccurrences(String str, char c) {
        int count = 0;
        for (char ch : str.toCharArray()) {
            if (ch == c) count++;
        }
        return count;
    }
}
