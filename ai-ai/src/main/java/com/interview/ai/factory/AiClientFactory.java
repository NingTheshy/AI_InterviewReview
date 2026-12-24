package com.interview.ai.factory;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interview.ai.config.AiProperties;
import com.interview.ai.config.AiProviderPolicy;
import com.interview.ai.config.AiProviderProperties;
import com.interview.ai.config.DashScopeAsrProperties;
import com.interview.ai.client.SpringAiDeepSeekLlmClient;
import com.interview.ai.client.SpringAiDashScopeAsrClient;
import com.interview.ai.entity.AiConfig;
import com.interview.ai.mapper.AiConfigMapper;
import com.interview.ai.model.dashscope.DashScopeFileTranscriptionModel;
import com.interview.ai.security.AiConfigSecretCipher;
import com.interview.ai.service.AsrClient;
import com.interview.ai.service.LlmClient;
import com.interview.common.constant.ConfigType;
import com.interview.common.constant.ErrorCode;
import com.interview.common.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Duration;
import org.springframework.util.StringUtils;

/**
 * 根据数据库配置或任务快照构建 Spring AI 客户端。
 *
 * <p>客户端按配置 ID、更新时间、供应商、模型和端点缓存；配置变更后使用新的缓存项。
 * 默认配置缺失时直接报错，不跨供应商回退。注册表保留显式注册入口，不参与默认配置选择。</p>
 * <p>任务快照包含加密凭据，保证已启动任务不受管理员后续修改影响。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiClientFactory {

    private final AiConfigMapper aiConfigMapper;
    private final AiConfigSecretCipher secretCipher;
    private final AiProperties aiProperties;
    private final DashScopeAsrProperties dashScopeAsrProperties;
    private final ObjectMapper objectMapper;

    private final Map<String, AsrClient> dynamicAsrCache = new ConcurrentHashMap<>();
    private final Map<String, LlmClient> dynamicLlmCache = new ConcurrentHashMap<>();

    /** ASR 客户端注册表：provider 名称 -> AsrClient 实例 */
    private final Map<String, AsrClient> asrRegistry = new HashMap<>();

    /** LLM 客户端注册表：provider 名称 -> LlmClient 实例 */
    private final Map<String, LlmClient> llmRegistry = new HashMap<>();

    /** 注册 ASR 客户端；同名 provider 的后注册实例会替换旧实例。 */
    public void registerAsrClient(String provider, AsrClient client) {
        asrRegistry.put(provider, client);
        log.info("注册 ASR 提供商: provider={}", provider);
    }

    /** 注册 LLM 客户端；同名 provider 的后注册实例会替换旧实例。 */
    public void registerLlmClient(String provider, LlmClient client) {
        llmRegistry.put(provider, client);
        log.info("注册 LLM 提供商: provider={}", provider);
    }

    /**
     * 按 provider 名称获取 ASR 客户端
     */
    public AsrClient getAsrClient(String provider) {
        AiConfig config = findEnabledByProvider(provider, ConfigType.ASR);
        return buildAsr(config);
    }

    /**
     * 按 provider 名称获取 LLM 客户端
     */
    public LlmClient getLlmClient(String provider) {
        AiConfig config = findEnabledByProvider(provider, ConfigType.LLM);
        return buildLlm(config);
    }

    /**
     * 读取启用且测试成功的默认 ASR 配置；缺少默认项时拒绝调用。
     */
    public AsrClient getDefaultAsrClient() {
        return buildAsr(defaultConfig(ConfigType.ASR));
    }

    /**
     * 读取启用且测试成功的默认文本配置；缺少默认项时拒绝调用。
     */
    public LlmClient getDefaultLlmClient() {
        return buildLlm(defaultConfig(ConfigType.LLM));
    }

    /**
     * 按 ID 校验配置类型和启用状态；仅当 ID 为空时使用默认 ASR 配置。
     */
    public AsrClient getAsrClientByConfigId(Long configId) {
        return configId == null ? getDefaultAsrClient() : buildAsr(requireConfig(configId, ConfigType.ASR));
    }

    /**
     * 按 ID 校验配置类型和启用状态；仅当 ID 为空时使用默认文本配置。
     */
    public LlmClient getLlmClientByConfigId(Long configId) {
        return configId == null ? getDefaultLlmClient() : buildLlm(requireConfig(configId, ConfigType.LLM));
    }

    /**
     * 冻结当前默认配置的完整运行参数，并将含密钥的 JSON 整体加密。
     *
     * @param configType 本次任务需要的模型类型
     * @return 可持久化到面试记录的加密配置快照
     */
    public String snapshotDefault(ConfigType configType) {
        try {
            // 1. 解析当前默认配置及实际使用的凭据，保证快照能够独立还原本次调用。
            AiConfig config = defaultConfig(configType);
            RuntimeConfig runtime = toRuntime(config);
            // 2. 完整运行配置含 API Key，必须整体加密后才能持久化到面试任务。
            return secretCipher.encrypt(objectMapper.writeValueAsString(runtime));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(), "生成AI配置快照失败: " + e.getMessage());
        }
    }

    /**
     * 从任务快照恢复 ASR 客户端，不重新读取当前默认配置。
     */
    public AsrClient getAsrClientFromSnapshot(String snapshot) {
        return buildAsr(fromSnapshot(snapshot, ConfigType.ASR));
    }

    /**
     * 从任务快照恢复文本客户端，保证同一任务使用冻结的模型参数。
     */
    public LlmClient getLlmClientFromSnapshot(String snapshot) {
        return buildLlm(fromSnapshot(snapshot, ConfigType.LLM));
    }

    /** 返回不含密钥的快照元数据，供缓存和审计隔离使用。 */
    public SnapshotMetadata snapshotMetadata(String snapshot, ConfigType type) {
        RuntimeConfig runtime = fromSnapshot(snapshot, type);
        return new SnapshotMetadata(runtime.id(), runtime.provider(), runtime.modelName(), runtime.version());
    }

    private AiConfig defaultConfig(ConfigType configType) {
        LambdaQueryWrapper<AiConfig> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(AiConfig::getConfigType, configType.getCode());
        wrapper.eq(AiConfig::getIsDefault, 1);
        wrapper.eq(AiConfig::getStatus, 1);
        wrapper.eq(AiConfig::getTestStatus, 1);

        AiConfig defaultConfig = aiConfigMapper.selectOne(wrapper);
        if (defaultConfig == null) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(),
                    "未配置已启用且测试成功的默认" + configType.getDescription());
        }
        return defaultConfig;
    }

    private AiConfig findEnabledByProvider(String provider, ConfigType type) {
        AiConfig config = aiConfigMapper.selectOne(new LambdaQueryWrapper<AiConfig>()
                .eq(AiConfig::getProvider, provider)
                .eq(AiConfig::getConfigType, type.getCode())
                .eq(AiConfig::getStatus, 1)
                .orderByDesc(AiConfig::getIsDefault)
                .last("LIMIT 1"));
        if (config == null) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(), "没有可用的AI配置: " + provider);
        }
        return config;
    }

    private AiConfig requireConfig(Long id, ConfigType type) {
        AiConfig config = aiConfigMapper.selectById(id);
        if (config == null || !Integer.valueOf(type.getCode()).equals(config.getConfigType())
                || !Integer.valueOf(1).equals(config.getStatus())) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(), "AI配置不存在、类型错误或已停用");
        }
        return config;
    }

    private AsrClient buildAsr(AiConfig config) {
        return buildAsr(toRuntime(config));
    }

    private AsrClient buildAsr(RuntimeConfig runtime) {
        // 1. 校验供应商和模型白名单，明确拒绝不支持的 ASR 协议组合。
        if (!"dashscope".equalsIgnoreCase(runtime.provider())) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(), "当前仅支持 DashScope 语音识别");
        }
        if (!DashScopeFileTranscriptionModel.SUPPORTED_MODELS.contains(runtime.modelName())) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(),
                    "不支持的 DashScope ASR 模型: " + runtime.modelName());
        }
        // 2. 按配置版本缓存 Spring AI 适配器；配置更新后使用新的缓存项。
        return dynamicAsrCache.computeIfAbsent(runtime.cacheKey(), ignored -> {
            AiProviderProperties properties = runtime.toProperties();
            return new SpringAiDashScopeAsrClient(
                    new DashScopeFileTranscriptionModel(properties, dashScopeAsrProperties),
                    properties.getModelName());
        });
    }

    private LlmClient buildLlm(AiConfig config) {
        return buildLlm(toRuntime(config));
    }

    private LlmClient buildLlm(RuntimeConfig runtime) {
        // 同一配置版本复用客户端；只构建已支持的 DeepSeek 客户端，不跨供应商自动降级。
        return dynamicLlmCache.computeIfAbsent(runtime.cacheKey(), ignored -> {
            AiProviderProperties properties = runtime.toProperties();
            if ("deepseek".equalsIgnoreCase(runtime.provider())) {
                SpringAiDeepSeekLlmClient client = new SpringAiDeepSeekLlmClient(properties);
                client.setCallTimeout(Duration.ofSeconds(properties.getTimeoutSeconds()));
                return client;
            }
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(),
                    "不支持的文本模型供应商: " + runtime.provider());
        });
    }

    /**
     * 校验模型与端点并解析凭据；数据库未填写密钥时才读取对应供应商的环境配置。
     */
    private RuntimeConfig toRuntime(AiConfig config) {
        // 1. 先验证供应商、模型和端点组合，再读取凭据，避免构建无效客户端。
        AiProviderPolicy.validate(config.getConfigType(), config.getProvider(), config.getModelName(),
                config.getApiEndpoint());
        String apiKey = secretCipher.decrypt(config.getApiKey());
        // 2. 数据库密钥优先；只有未填写时才读取对应供应商的环境配置。
        if (!StringUtils.hasText(apiKey)) {
            AiProviderProperties fallback = aiProperties.getProvider(config.getProvider());
            apiKey = fallback == null ? null : fallback.getApiKey();
        }
        if (!StringUtils.hasText(apiKey) || apiKey.startsWith("your_")) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(), "AI配置缺少可用API Key");
        }
        // 3. 统一端点尾部斜杠，并将更新时间作为运行版本，隔离修改前后的客户端缓存。
        String endpoint = config.getApiEndpoint() == null ? "" : config.getApiEndpoint().replaceAll("/+$", "");
        return new RuntimeConfig(config.getId(), config.getProvider(), config.getModelName(), endpoint,
                apiKey, config.getConfigType(), String.valueOf(config.getUpdatedAt()));
    }

    /**
     * 解密并校验快照类型及供应商策略；损坏或类型不符的快照明确失败。
     */
    private RuntimeConfig fromSnapshot(String snapshot, ConfigType type) {
        try {
            RuntimeConfig runtime = objectMapper.readValue(secretCipher.decrypt(snapshot), RuntimeConfig.class);
            if (runtime.configType() != type.getCode()) throw new IllegalArgumentException("配置类型不匹配");
            AiProviderPolicy.validate(runtime.configType(), runtime.provider(), runtime.modelName(),
                    runtime.apiEndpoint());
            return runtime;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.AI_CONFIG_NOT_FOUND.getCode(), "AI配置快照不可用: " + e.getMessage());
        }
    }

    public record RuntimeConfig(Long id, String provider, String modelName, String apiEndpoint,
                                String apiKey, int configType, String version) {
        String cacheKey() { return id + ":" + version + ":" + provider + ":" + modelName + ":" + apiEndpoint; }

        AiProviderProperties toProperties() {
            AiProviderProperties properties = new AiProviderProperties();
            properties.setApiKey(apiKey);
            properties.setApiEndpoint(apiEndpoint);
            properties.setModelName(modelName);
            return properties;
        }
    }

    public record SnapshotMetadata(Long configId, String provider, String modelName, String version) {}
}
