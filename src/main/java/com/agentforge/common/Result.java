package com.agentforge.common;

import lombok.Data;

/**
 * 统一返回体。
 *
 * 所有接口都返回这个结构，前端只需要判断一次 code：
 *   { "code": 200, "message": "success", "data": {...} }
 *
 * 为什么不直接返回实体？
 *   1. 前端无法区分「请求成功但业务失败」（如"用户名已存在"）
 *   2. 错误信息没有统一的位置放
 *   3. 容易不小心把 password 之类的敏感字段返回出去
 */
@Data
public class Result<T> {

    /** 业务状态码：200 成功，其他为失败 */
    private Integer code;

    /** 提示信息 */
    private String message;

    /** 数据，失败时为 null */
    private T data;

    private Result(Integer code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> Result<T> success(T data) {
        return new Result<>(200, "success", data);
    }

    public static <T> Result<T> success(String message, T data) {
        return new Result<>(200, message, data);
    }

    public static <T> Result<T> error(Integer code, String message) {
        return new Result<>(code, message, null);
    }
}