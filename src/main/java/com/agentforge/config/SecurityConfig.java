package com.agentforge.config;

import com.agentforge.constant.SecurityConstants;
import com.agentforge.filter.JwtAuthenticationFilter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;

/**
 * Spring Security 配置。
 * <p>
 * 做五件事：
 * 1. 放行白名单（让 Swagger 能打开）
 * 2. 关掉 formLogin / httpBasic（默认的登录框和登录页）
 * 3. 配置 exceptionHandling —— 未认证返回 401、权限不足返回 403，且都是统一的 JSON
 * 4. 把 JwtAuthenticationFilter 插进过滤器链
 * 5. 暴露 PasswordEncoder Bean
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    /**
     * 构造器注入 JWT 过滤器。
     * <p>
     * ⚠️ 这里注入的是 Spring 容器里的同一个实例（它是 @Component），
     * 不是 new 一个新的 —— 否则过滤器里的依赖会失效。
     */
    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        // 关 CSRF：它防的是「浏览器自动带 Cookie」的伪造请求。
        // csrf（Cross-Site Request Forgery，跨站请求伪造）定义：攻击者诱导**已登录**的用户，
        // 在用户不知情的情况下，向用户已登录的网站发起攻击者构造好的请求（转账、改密码、发帖等），
        // 服务器把这个请求当成用户本人的合法操作来执行。
        //
        // 我们用 JWT（放 Authorization 头），不依赖 Cookie，所以没这个风险。
        http
                .csrf(csrf -> csrf.disable()
                )

                // 关掉默认登录页和 HTTP Basic 弹窗 —— 这两个就是登录框的来源
                .formLogin(form -> form.disable()
                )
                .httpBasic(basic -> basic.disable()
                )
                // 无状态：不创建 HttpSession，每个请求靠 token 自证身份
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )

                // ---------- 统一认证/授权异常响应 ----------
                //
                // ⚠️ 为什么必须自己写：
                // 这两个异常在【过滤器链】里就被拦截了，根本走不到 @RestControllerAdvice，
                // 所以 GlobalExceptionHandler 完全管不到它们。
                // 而且我们已经关掉了 formLogin / httpBasic，
                // Spring Security 失去了默认的"未登录怎么办"处理方式，
                // 不自己定义的话，前端会拿到一个空响应体的 401/403。
                .exceptionHandling(ex -> ex
                        // 未认证：没带 token / token 无效 / token 已过期 / token 已登出
                        .authenticationEntryPoint((request, response, authException) ->
                                writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, 401, "请先登录")
                        )
                        // 已认证但权限不足：例如用普通用户 token 访问仅管理员可用的接口
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                writeJson(response, HttpServletResponse.SC_FORBIDDEN, 403, "权限不足")
                        )
                )

                .authorizeHttpRequests(auth -> auth
                        // ⚠️ 顺序不能反：先白名单，再 anyRequest
                        // Spring Security 按声明顺序匹配，先匹配到的生效
                        .requestMatchers(SecurityConstants.WHITE_LIST).permitAll()
                        // 管理端接口只允许 ADMIN（第 1 步还没有这类接口，先留好规则）
                        .requestMatchers(HttpMethod.POST, "/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                )

                // ⚠️ 把 JWT 过滤器插在 UsernamePasswordAuthenticationFilter 之前。
                //
                // 为什么是这个位置：
                // 它后面的 AuthorizationFilter 要读 SecurityContext 来判断权限，
                // 所以必须【在它之前】把身份写好。
                // UsernamePasswordAuthenticationFilter 是 Spring Security
                // 处理表单登录的位置，我们的 JWT 认证本质上替代了它，
                // 插在它之前是最常见的做法。
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * 把响应写成统一格式的 JSON。
     * <p>
     * ⚠️ 必须设置 charset=UTF-8，否则中文提示会显示成乱码。
     * <p>
     * 手动拼 JSON 而不是用 Jackson：
     * 这里只有 code / message / data 三个字段，且 data 恒为 null，
     * 手动拼更直观，也不用引入 ObjectMapper 依赖。
     */
    private void writeJson(HttpServletResponse response, int httpStatus, int code, String message)
            throws IOException {
        response.setStatus(httpStatus);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(
                "{\"code\":" + code + ",\"message\":\"" + message + "\",\"data\":null}"
        );
    }

    /**
     * 密码编码器。
     * <p>
     * ⚠️ 必须暴露成 Bean，不要在 UserService 里自己 new BCryptPasswordEncoder()。
     * 否则会出现两个实例、两套强度配置，
     * 导致「明明密码对却认证失败」这种极难排查的问题。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}