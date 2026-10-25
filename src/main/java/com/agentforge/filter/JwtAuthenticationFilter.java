package com.agentforge.filter;

import com.agentforge.constant.SecurityConstants;
import com.agentforge.security.LoginUser;
import com.agentforge.service.TokenVersionService;
import com.agentforge.utils.JwtUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * JWT 认证过滤器。
 * <p>
 * 每个请求都会经过这里，做五件事：
 * 1. 白名单路径 → 直接放行，不解析 token
 * 2. 没带或格式不对的 Authorization 头 → 放行（不返回 401）
 * 3. 检查登出黑名单 → 命中则不设置身份，放行
 * 4. 解析 token 并验签 → 通过则把身份写进 SecurityContext
 * 5. 无论成功失败，最后都要放行到后续过滤器
 * <p>
 * ⚠️ 本过滤器【从不返回 401】。
 * 它只负责一件事：能识别出身份就写进 SecurityContext，识别不出就什么都不做。
 * "未登录该不该被拦截"由后面的 AuthorizationFilter 判断，
 * 401/403 的响应体统一由 SecurityConfig 的 exceptionHandling 产出 ——
 * 这样响应格式只有一处定义，不会出现两套。
 * <p>
 * ⚠️ 继承 OncePerRequestFilter 而不是实现 Filter：
 * Servlet 规范里，一个请求可能因为 forward/include 而多次经过同一个 Filter。
 * OncePerRequestFilter 保证「每个请求只执行一次」。
 */
@Slf4j
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtils jwtUtils;
    private final RedisTemplate<String, Object> redisTemplate;
    private final TokenVersionService tokenVersionService;

    /** 构造器注入 */
    public JwtAuthenticationFilter(JwtUtils jwtUtils,
                                   RedisTemplate<String, Object> redisTemplate,
                                   TokenVersionService tokenVersionService) {
        this.jwtUtils = jwtUtils;
        this.redisTemplate = redisTemplate;
        this.tokenVersionService = tokenVersionService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        String requestUri = request.getRequestURI();

        // ---------- 1. 白名单：直接放行 ----------
        // 公开接口没有 token 是正常的，不需要也不应该去解析。
        if (SecurityConstants.isPublicPath(requestUri)) {
            filterChain.doFilter(request, response);
            return;
        }

        // ---------- 2. 取 Authorization 头 ----------
        String authHeader = request.getHeader("Authorization");

        // 没带 token，或格式不对 → 直接放行。
        //
        // ⚠️ 这里【不返回 401】！因为"未登录"的最终判定权在 Spring Security 的
        // AuthorizationFilter 手里。我们只是"没能识别出身份"，放行后
        // 由 Security 根据接口是否需要认证来统一处理。
        // 好处：401 的响应格式统一由 SecurityConfig 的 exceptionHandling 控制，
        // 不会出现"过滤器返回一种格式、Security 返回另一种格式"的混乱。
        if (!StringUtils.hasText(authHeader) || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(7);

        // ---------- 3. 登出黑名单检查 ----------
        // JWT 是无状态的，服务端没法主动作废 token。
        // 所以登出时把 token 写进 Redis 黑名单，key 的 TTL = token 剩余有效期，
        // 这样记录会随 token 自然过期而自动清理，不会无限堆积。
        //
        // ⚠️ 这一步必须在解析 token 之前 —— 已登出的 token 即使签名有效也要拒绝。
        Boolean blacklisted = redisTemplate.hasKey("jwt:blacklist:" + token);
        if (Boolean.TRUE.equals(blacklisted)) {
            log.warn("使用了已登出的 token，uri={}", requestUri);
            // ⚠️ 这里【不自己写响应体】，只是"不设置身份"然后放行。
            //    后面 AuthorizationFilter 会判定为未认证，
            //    统一由 SecurityConfig 的 authenticationEntryPoint 产出 401 JSON。
            //    好处：401 的响应格式只有一处定义，不会出现两套。
            filterChain.doFilter(request, response);
            return;
        }

        // ---------- 4. 解析 token 并写入 SecurityContext ----------
        try {
            // ⚠️ 这里可能抛异常：
            // 签名不匹配（token 被篡改 / 密钥不对）
            // 格式非法（不是三段式）
            // token 已过期
            // 所以必须 try-catch。绝不能把异常直接冒出去变成 500 ——
            // token 有问题是一个正常的业务分支（401），不是服务器故障。
            if (!jwtUtils.isTokenExpired(token)) {
                Long userId = jwtUtils.getUserIdFromToken(token);
                String username = jwtUtils.getUsernameFromToken(token);
                String role = jwtUtils.getRoleFromToken(token);

                // ---------- 4.1 校验令牌版本（改密码后旧 token 立即失效）----------
                //
                // ⚠️ 为什么要在验签之后再查一次库/缓存：
                //    JWT 的签名只能证明「这个 token 是我签发的、没被改过」，
                //    证明不了「它现在还有效」。改密码、强制下线这类操作
                //    需要在服务端有"作废"的能力，而 JWT 本身不提供。
                //    版本号就是最小的作废机制：token 里带 tv，库里存当前值，不相等即作废。
                //
                // ⚠️ 版本号取不到（用户被删）或 token 里没有 tv（功能上线前签发的老 token）
                //    一律按"失效"处理 —— 宁要求重新登录，不放行可疑 token。
                Integer tokenVersion = jwtUtils.getTokenVersionFromToken(token);
                Integer currentVersion = tokenVersionService.currentVersion(userId);

                if (tokenVersion == null || currentVersion == null
                        || !currentVersion.equals(tokenVersion)) {
                    log.warn("令牌版本已失效，不设置身份：uri={}, tokenVersion={}, currentVersion={}",
                            requestUri, tokenVersion, currentVersion);
                    // 不写 SecurityContext → 后面的 AuthorizationFilter 判定为未认证 → 401
                } else {
                    // 把身份信息封装成 LoginUser（UserDetails 实现），作为 principal。
                    // "ROLE_" 前缀的拼接逻辑在 LoginUser 构造器里，这里不用关心。
                    LoginUser loginUser = new LoginUser(userId, username, role);

                    // 构造已认证的 Authentication 对象。
                    // 三个部分的填充：
                    //   principal   = loginUser（主体，Controller 靠它拿 userId）
                    //   credentials = null（JWT 场景不需要密码）
                    //   authorities = loginUser.getAuthorities()（权限列表，供 hasRole 判断）
                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    loginUser, null, loginUser.getAuthorities());

                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            }
            // 如果 isTokenExpired 返回 true，就不设置 Authentication。
            // 放行后由 AuthorizationFilter 判定为「未认证」→ 401。
        } catch (Exception e) {
            // ⚠️ 绝不能不记日志就吞掉异常 —— 否则 token 有问题时排查无门。
            // 这里用 warn 而不是 error：token 无效是常见的正常情况
            // （比如 token 过期、用户手改过），不是系统故障。
            // 用 error 会把日志刷满，真正的系统故障会被淹没。
            log.warn("JWT 解析失败：uri={}, 原因={}", requestUri, e.getMessage());
            SecurityContextHolder.clearContext();
        }

        // ---------- 5. 放行 ----------
        // ⚠️ 无论如何都必须调用这一行。
        // 忘了它，请求会永远卡在这个 Filter 里，客户端一直等到超时。
        filterChain.doFilter(request, response);
    }
}
