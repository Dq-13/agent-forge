package com.agentforge.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 修改密码请求。
 * <p>
 * ⚠️ 为什么要求提供【原密码】：
 * 防止"token 泄露后攻击者直接改密码锁死账号"。改密码是敏感操作，
 * 必须再证明一次"你是本人"，不能只凭一个可能被偷走的 token。
 * <p>
 * ⚠️ 为什么新密码只校验长度、不校验复杂度：
 * 复杂度规则（必须含大小写/数字/符号）会逼用户写 "Password1!" 这种
 * 既难记又不安全的密码。真正有效的是<b>长度</b>和<b>黑名单</b>。
 * 这里先用长度做最低门槛，密码黑名单（如 CheckPwnedPassword）属于后续工作。
 */
@Data
public class ChangePasswordRequest {

    @NotBlank(message = "原密码不能为空")
    @Size(max = 100, message = "原密码长度不能超过 100 个字符")
    private String oldPassword;

    /**
     * ⚠️ 下限 6 与 RegisterRequest 保持一致 ——
     * 如果这里比注册时更严，会出现"注册能通过、改密码反而通不过"的荒谬情况。
     */
    @NotBlank(message = "新密码不能为空")
    @Size(min = 6, max = 100, message = "新密码长度需在 6~100 个字符之间")
    private String newPassword;
}
