package com.agentforge.constant;

/**
 * 安全相关常量：白名单的单一来源。
 * <p>
 * 白名单会被两处用到，所以抽出来：
 * 1. SecurityConfig          —— 决定哪些路径 permitAll（授权）
 * 2. JwtAuthenticationFilter —— 决定哪些路径跳过 token 解析（认证）
 * <p>
 * 两处各写一份的话，以后加公开接口漏改一处，就会出现
 * 「Filter 放行了但 SecurityConfig 没放行」（接口 401）
 * 或「SecurityConfig 放行了但 Filter 还去解析 token」（解析报错）。
 */
public final class SecurityConstants {

    /**
     * 工具类，禁止实例化
     */
    private SecurityConstants() {
    }

    /**
     * 无需登录即可访问的公开路径。
     * <p>
     * ⚠️ Swagger 为什么必须加两条：
     * /swagger-ui.html   —— 浏览器直接打开的页面
     * /v3/api-docs/**    —— 页面加载后，前端用 XHR 去拿接口定义
     * 少配后面那条，现象是「页面能打开，但接口列表是空的」。
     */
    public static final String[] WHITE_LIST = {
            // 认证接口
            "/auth/login",
            "/auth/register",

            // Swagger / OpenAPI 文档
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/v3/api-docs/**",
            "/swagger-resources/**",
            "/webjars/**",

            // 运维探活（K8s / Docker healthcheck / 负载均衡器都要能免登录访问）
            // ⚠️ 只放行 health —— /actuator/env、/actuator/beans 这类必须锁死，
            //    env 会打出全部环境变量（含数据库密码）
            "/actuator/health"
    };

    /**
     * 判断某个请求路径是否属于公开路径。
     * <p>
     * 支持两种写法：
     * 精确匹配："/auth/login"
     * 前缀匹配："/swagger-ui/**" 表示 /swagger-ui/ 下的所有路径
     *
     * @param requestUri 请求路径，如 /auth/login
     */
    public static boolean isPublicPath(String requestUri) {
        if (requestUri == null) {
            return false;
        }
        for (String pattern : WHITE_LIST) {
            if (pattern.endsWith("/**")) {
                // 去掉末尾的 "**"，保留斜杠：
                //   "/swagger-ui/**"  →  "/swagger-ui/"
                String prefix = pattern.substring(0, pattern.length() - 2);
                if (requestUri.startsWith(prefix)) {
                    return true;
                }
            } else if (pattern.equals(requestUri)) {
                return true;
            }
        }
        return false;
    }
}