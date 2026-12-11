package com.interview.interview.service;

/** 简历后台解析任务。 */
public interface ResumeAsyncService {
    /**
     * 异步解析指定简历，仅允许当前处理令牌对应的任务提交结果。
     */
    void parse(Long resumeId, String processingToken);
}
