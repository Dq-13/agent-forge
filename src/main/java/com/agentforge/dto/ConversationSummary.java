package com.agentforge.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话列表里的一行。
 * <p>
 * ⚠️ 为什么单独建 DTO 而不是直接返回 {@code Conversation} 实体：
 * <ul>
 *   <li>实体里的 {@code userId} 是内部字段，前端不需要（也不该）看到</li>
 *   <li>以后实体加了 {@code deleted}、{@code extraInfo} 之类的列，
 *       直接返回实体会把它们一并泄露出去</li>
 * </ul>
 * 这和登录接口不返回 {@code User} 实体（避免带出 password）是同一个原则。
 */
@Data
@AllArgsConstructor
public class ConversationSummary {

    /** 会话 id，前端用它调消息查询接口 */
    private String conversationId;

    /** 会话标题（首条用户消息的截断） */
    private String title;

    private LocalDateTime createTime;

    /**
     * 最后活跃时间。
     * <p>
     * 列表按它倒序排 —— 用户最关心"最近聊的是哪个"，
     * 而不是"最早建的是哪个"。
     */
    private LocalDateTime updateTime;
}
