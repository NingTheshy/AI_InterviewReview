package com.interview.common.exception;

import lombok.Getter;

/** 将冷却时间传给调用方，不把 HTTP 依赖引入验证码状态层。 */
@Getter
public class RetryableBusinessException extends BusinessException {
    private final long retryAfterSeconds;
    public RetryableBusinessException(int code, String message, long retryAfterSeconds) {
        super(code, message);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }
}
