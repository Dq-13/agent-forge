package com.agentforge.security;

import lombok.Getter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 登录用户主体 —— 放进 Authentication 的 principal 里，供业务代码获取当前用户。
 * <p>
 * ⚠️ 为什么需要这个类（对比原来把 userId 塞进 details 的做法）：
 * <p>
 * 原来 Filter 里写 {@code authentication.setDetails(userId)}，
 * Controller 里写 {@code (Long) authentication.getDetails()}。
 * 这两者的类型关系【没有任何代码或编译器保证】—— 只存在于写代码的人脑子里。
 * 一旦 Filter 改成塞别的类型，编译照过，运行时才在另一个文件里抛 ClassCastException。
 * <p>
 * 而且语义上是错的：{@code details} 字段原本的用途是"请求元数据"
 * （Spring 的 UsernamePasswordAuthenticationFilter 往里放 remoteAddress、sessionId），
 * 不是"用户是谁"。userId 该放在 principal 里。
 * <p>
 * 本类带来的好处：
 * <ul>
 *   <li><b>类型安全</b> —— Controller 写 {@code (LoginUser) auth.getPrincipal()}，类型不对编译就报错</li>
 *   <li><b>语义正确</b> —— userId/username/role 都是"主体信息"，放 principal 名副其实</li>
 *   <li><b>可扩展</b> —— 以后要带 tenantId、手机号，加字段即可，不用再找地方塞</li>
 *   <li><b>IDE 友好</b> —— {@code loginUser.get} 有代码补全</li>
 * </ul>
 * <p>
 * 说明：本类不实现 {@code Serializable}。如果哪天要把它放进 HttpSession 或 Redis
 * （JWT 无状态场景不需要），必须补上 —— 否则会抛 NotSerializableException。
 */
@Getter
public class LoginUser implements UserDetails {

    /** 用户 id —— 业务代码最常用的字段 */
    private final Long userId;

    private final String username;

    /** 角色，不带 ROLE_ 前缀，如 "user" / "admin" */
    private final String role;

    /** 权限列表，本类内部根据 role 生成，如 [ROLE_USER] */
    private final List<GrantedAuthority> authorities;

    /**
     * 从 JWT 的声明构造主体对象。
     *
     * @param userId   token 里的 userId
     * @param username token 里的 sub
     * @param role     token 里的 role（不带 ROLE_ 前缀）
     */
    public LoginUser(Long userId, String username, String role) {
        this.userId = userId;
        this.username = username;
        this.role = role;

        // ⚠️ 权限名必须拼上 "ROLE_" 前缀。
        // Spring Security 的 hasRole("ADMIN") 会自动查找 "ROLE_ADMIN"；
        // 而 hasAuthority("ADMIN") 不加前缀。
        // 两者混用就会出现「明明有 admin 角色却 403」。
        List<GrantedAuthority> list = new ArrayList<>();
        list.add(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()));
        this.authorities = list;
    }

    // ================= UserDetails 接口实现 =================

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    /**
     * 密码。
     * <p>
     * ⚠️ 恒返回 null —— 这是有意的设计，不是偷懒。
     * <p>
     * JWT 认证场景下，每个请求都靠【验签】证明身份，不需要再核对密码。
     * 所以本对象里【刻意不持有密码】（连哈希都不存），
     * 从结构上杜绝"密码被序列化进 JSON 返回给前端"这类泄露。
     */
    @Override
    public String getPassword() {
        return null;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    /**
     * 账号是否可用。
     * <p>
     * 恒返回 true —— 因为"用户是否被禁用"这件事，在签发 token 时就已经判断过了。
     * 如果以后要在运行期支持"禁用用户后立刻失效"，应该用 token 版本号机制，
     * 而不是在这里查库（那会破坏 JWT 的无状态性，每个请求多一次 DB 查询）。
     */
    @Override
    public boolean isEnabled() {
        return true;
    }
}
