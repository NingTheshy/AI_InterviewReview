package com.interview.common.constant.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步任务线程池配置
 * <p>
 * 配置用于面试异步处理的线程池，支持核心线程数、最大线程数、队列容量等参数。
 * 拒绝策略采用 AbortPolicy。AI 任务可能持续数分钟甚至更久，绝不能回退到上传请求线程执行。
 * </p>
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    @Value("${async.core-pool-size:4}")
    private int corePoolSize;

    @Value("${async.max-pool-size:8}")
    private int maxPoolSize;

    @Value("${async.queue-capacity:100}")
    private int queueCapacity;

    @Value("${async.thread-name-prefix:interview-async-}")
    private String threadNamePrefix;

    /**
     * 建立有界后台线程池；队列饱和时抛出拒绝异常，由业务提交方可靠回写失败状态。
     */
    @Bean("asyncExecutor")
    public Executor asyncExecutor() {
        // 1. 为 AI 及简历后台任务设置有界线程数和队列，控制并发及排队内存占用。
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix(threadNamePrefix);
        // 2. 队列满时明确拒绝，由提交方回写失败；不能让上传请求线程代为执行耗时任务。
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }
}
