package com.agentforge.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 登录请求。
 *
 * 注意：这里不校验密码复杂度（@Pattern 之类），只校验"非空 + 长度上限"。
 * 原因：登录时密码是要去比对的，规则应该和注册时保持一致；
 *      如果登录时校验复杂度，会造成"老密码不符合新规则就登不进来"的问题。
 */
@Data
public class LoginRequest {

    @NotBlank(message = "用户名不能为空")
    @Size(max = 30, message = "用户名长度不能超过 30 个字符")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(max = 100, message = "密码长度不能超过 100 个字符")
    private String password;
}