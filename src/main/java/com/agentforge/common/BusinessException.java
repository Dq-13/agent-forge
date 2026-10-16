package com.agentforge.common;

import lombok.Getter;

/**
 * 业务异常：表示「可预期的、应该告诉用户的」错误。
 *
 * 和普通 Exception 的区别：
 *   - 普通 Exception（如 NullPointerException）→ 是 bug，用户不该看到细节，返回"系统繁忙"
 *   - BusinessException（如"用户名已存在"）→ 是正常业务分支，直接把 message 返回给用户
 *
 * 全局异常处理器会单独捕获它，不会走兜底的 500。
 */
@Getter
public class BusinessException extends RuntimeException {

    /** 业务错误码，默认 400 */
    private final Integer code;

    public BusinessException(String message) {
        super(message);
        this.code = 400;
    }

    public BusinessException(Integer code, String message) {
        super(message);
        this.code = code;
    }
}