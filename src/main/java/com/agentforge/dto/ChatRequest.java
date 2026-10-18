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
    /**
     * 会话 id。
     * <p>
     * ⚠️ 可以为空 —— 为空表示"开启一个新会话"，服务端会生成一个并存到响应里返回。
     * 前端拿到后，后续对话都带上它，模型就能看到之前的上下文。
     * <p>
     * ⚠️ 这个值虽然由客户端传来，但【不能直接信任】。
     * 服务端会校验它的前缀必须是 "u{当前用户id}:"，
     * 否则用户可以伪造别人的会话 id，读到别人的对话内容（越权）。
     * 校验逻辑见 AgentController#resolveConversationId。
     * <p>
     * ⚠️ 长度上限是 64 而不是随手写个 100 —— 校验规则必须和存储容量对齐：
     * 数据库列 SPRING_AI_CHAT_MEMORY.conversation_id 是 VARCHAR(64)。
     * 如果这里放宽到 100，客户端传 80 字符的 id 能通过参数校验，
     * 但写库时会报 Data too long for column，最终变成一个 500 错误
     * （用户看到"系统繁忙"，实际是入参没约束住）。
     */
    @Size(max = 64, message = "会话 id 长度不能超过 64 个字符")
    private String conversationId;
}
