package com.agentforge.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 登录响应。
 *
 * ⚠️ 这是防止密码泄露的结构性保障：
 *    这个类里没有 password 字段，所以哪怕有人手抖把 User 实体塞进来，
 *    编译器也会拦住 —— 类型不匹配。
 *
 * 对比另一种做法：在 User 实体的 password 上加 @JsonIgnore。
 *    那种做法是"用注解遮住问题"，一旦有人加个新接口忘了这回事就泄露了。
 *    用 DTO 是"结构上不可能泄露"，这才是正确姿势。
 */
@Data
@AllArgsConstructor
public class LoginResponse {

    /** JWT，前端后续请求放在 Authorization: Bearer <token> 里 */
    private String token;

    private Long id;

    private String username;

    private String role;
}