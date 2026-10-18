package com.agentforge.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 单轮对话的响应。
 * <p>
 * ⚠️ 为什么要把 conversationId 返回给前端：
 * 前端发第一条消息时不带 conversationId，服务端生成一个（带用户前缀），
 * 通过这里返回。前端保存它，后续每条消息都带上，才能形成"多轮对话"。
 * <p>
 * 如果只返回 answer 不返回 conversationId，前端就永远只能单轮问答 ——
 * 每次都是新会话，模型永远记不住上一句。
 */
@Data
@AllArgsConstructor
public class ChatReply {

    /** 本次对话所属的会话 id，前端需保存并在后续请求中回传 */
    private String conversationId;

    /** 模型的回答文本 */
    private String answer;
}