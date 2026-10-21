package com.agentforge.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("message")
public class ChatMessage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String conversationId;
    private String role;                 // "user" / "assistant"
    private String content;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}