package com.agentforge.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 单轮对话请求。
 * <p>
 * ⚠️ 为什么限制长度（@Size max = 4000）：
 * 大模型的上下文窗口是按 token 计费的，且长度有硬上限。不限制的话：
 * 1. 超长输入会被模型端直接拒绝，返回一个对用户毫无意义的错误；
 * 2. 恶意用户可以用超长文本刷爆 token 消耗（成本攻击）。
 * <p>
 * 4000 字符是当前的保守值 —— 略大于大多数正常提问，又远小于 deepseek-chat 的
 * 上下文上限。等第 4 步做多轮对话时，这里要改成"按 token 计数"而不是按字符数，
 * 因为中文一个字符约等于 1~2 token，字符数和 token 数不是一回事。
 */
@Data
public class ChatRequest {

    @NotBlank(message = "消息内容不能为空")
    @Size(max = 4000, message = "单条消息长度不能超过 4000 个字符")
    private String message;
}
