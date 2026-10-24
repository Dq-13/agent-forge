package com.agentforge.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 消息列表里的一条。
 * <p>
 * ⚠️ 为什么要带 token 用量：
 * 用户（或管理端）需要知道"这段对话花了多少"。用量存在 assistant 行上，
 * 所以在同一个响应里返回最方便 —— 前端渲染时把 assistant 行的用量挂在气泡下方即可。
 * user 行的三个 token 字段是 null（提问本身没有"用量"）。
 */
@Data
@AllArgsConstructor
public class MessageItem {

    /** 消息主键，前端可用于做 key / 定位 */
    private Long id;

    /** user / assistant */
    private String role;

    private String content;

    /** 输入 token，仅 assistant 行有值 */
    private Integer promptTokens;

    /** 输出 token，仅 assistant 行有值 */
    private Integer completionTokens;

    /** 总 token，仅 assistant 行有值 */
    private Integer totalTokens;

    private LocalDateTime createTime;
}
