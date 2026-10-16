package com.agentforge.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 当前登录用户信息 —— 供 GET /auth/me 返回。
 *
 * ⚠️ 同样不能直接返回 User 实体，因为里面有 password 字段。
 * 这也是为什么要专门建一个 DTO，而不是图省事直接返回实体。
 */
@Data
@AllArgsConstructor
public class UserInfoResponse {

    private Long id;

    private String username;

    private String role;

    /** 注册时间，可以顺便让前端展示"加入于 xxx" */
    private LocalDateTime createTime;
}
