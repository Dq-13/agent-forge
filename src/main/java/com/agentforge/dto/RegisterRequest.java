package com.agentforge.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 注册请求。
 *
 * ⚠️ 故意不包含 role 字段 —— 角色由后端写死为 "user"，不信任前端输入。
 *    如果这里留了 role，攻击者就能直接注册一个 admin 账号（提权漏洞）。
 */
@Data
public class RegisterRequest {

    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 30, message = "用户名长度需在 3~30 个字符之间")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 100, message = "密码长度需在 6~100 个字符之间")
    private String password;
}