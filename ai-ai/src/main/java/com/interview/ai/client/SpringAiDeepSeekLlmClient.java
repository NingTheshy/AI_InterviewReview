package com.interview.ai.client;

import com.interview.ai.config.AiProviderProperties;
import com.interview.ai.service.LlmClient;
import com.interview.common.constant.ErrorCode;
import com.interview.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于 Spring AI 的 DeepSeek 客户端。
 * <p>
 * 保持 {@link LlmClient} 契约不变，避免影响评分和运行时提供商路由。
 * 业务层仍接收纯文本响应；DeepSeek 请求协议、消息模型和响应提取由 Spring AI 负责。
 * </p>
 */
@Slf4j
public class SpringAiDeepSeekLlmClient implements LlmClient {

    private static final int MAX_RETRIES = 3;
    private static final long RETRY_BASE_DELAY_MS = 5000;

    private final AiProviderProperties properties;
    private final DeepSeekChatModel chatModel;

    /** 保持原有调用超时和重试策略，避免改变面试处理的失败语义。 */
    private Duration callTimeout = Duration.ofMinutes(5);

    public SpringAiDeepSeekLlmClient(AiProviderProperties properties) {
        this.properties = properties;

        DeepSeekApi deepSeekApi = DeepSeekApi.builder()
                .baseUrl(properties.getApiEndpoint())
                .apiKey(properties.getApiKey())
                .build();

        DeepSeekChatOptions options = DeepSeekChatOptions.builder()
                .model(properties.getModelName())
                .temperature(0.3)
                .build();

        this.chatModel = DeepSeekChatModel.builder()
                .deepSeekApi(deepSeekApi)
                .defaultOptions(options)
                .build();
    }

    /** 覆盖默认五分钟超时，供不同模型配置复用同一客户端实现。 */
    public void setCallTimeout(Duration timeout) {
        this.callTimeout = timeout;
    }

    /**
     * 通过 Spring AI 调用文本模型；普通异常采用有限次指数退避重试，业务异常直接向上抛出。
     */
    @Override
    public String call(String prompt, String systemPrompt, Long configId) {
        long startTime = System.currentTimeMillis();
        Exception lastException = null;

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                if (attempt > 0) {
                    long delay = RETRY_BASE_DELAY_MS * (1L << (attempt - 1));
                    log.warn("Spring AI DeepSeek 调用重试: attempt={}, delay={}ms, promptLength={}",
                            attempt, delay, prompt.length());
                    Thread.sleep(delay);
                }

                String result = doCall(prompt, systemPrompt);
                if (attempt > 0) {
                    log.info("Spring AI DeepSeek 调用重试成功: attempt={}, totalElapsed={}ms",
                            attempt, System.currentTimeMillis() - startTime);
                }
                return result;
            } catch (BusinessException e) {
                throw e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException(ErrorCode.AI_MODEL_CALL_FAILED.getCode(), "AI 模型调用被中断");
            } catch (Exception e) {
                lastException = e;
                log.warn("Spring AI DeepSeek 调用失败: attempt={}, elapsed={}ms, error={}",
                        attempt, System.currentTimeMillis() - startTime, e.getMessage());
            }
        }

        String message = lastException != null ? lastException.getMessage() : "未知异常";
        log.error("Spring AI DeepSeek 调用最终失败: 已重试{}次, totalElapsed={}ms, error={}",
                MAX_RETRIES, System.currentTimeMillis() - startTime, message);
        throw new BusinessException(ErrorCode.AI_MODEL_CALL_FAILED.getCode(),
                "AI 模型调用异常（已重试" + MAX_RETRIES + "次）: " + message);
    }

    /**
     * 将同步 Spring AI 调用放到 boundedElastic 线程池，并在等待结果时应用调用超时。
     *
     * <p>系统提示可为空；空模型响应转为空字符串，交由上层结构化输出校验处理。</p>
     */
    private String doCall(String prompt, String systemPrompt) {
        // 1. 用 Spring AI 消息类型分别承载系统规则和分析材料，保持两类输入的语义边界。
        List<Message> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(new SystemMessage(systemPrompt));
        }
        messages.add(new UserMessage(prompt));

        log.info("Spring AI DeepSeek 调用开始: promptLength={}, model={}, timeout={}s",
                prompt.length(), properties.getModelName(), callTimeout.getSeconds());
        long startTime = System.currentTimeMillis();

        // 2. 同步模型调用放入弹性线程池，并限制等待时间，避免业务线程无限挂起。
        String response = Mono.fromCallable(() -> chatModel.call(new Prompt(messages))
                        .getResult().getOutput().getText())
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(callTimeout)
                .block();

        log.info("Spring AI DeepSeek 调用完成: elapsed={}ms", System.currentTimeMillis() - startTime);
        return response != null ? response : "";
    }

    /**
     * 返回客户端使用的配置对象，供诊断与测试读取；调用方不应修改该共享对象。
     */
    public AiProviderProperties getProperties() {
        return properties;
    }
}
