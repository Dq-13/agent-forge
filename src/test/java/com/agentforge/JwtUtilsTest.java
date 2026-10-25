package com.agentforge;

import com.agentforge.utils.JwtUtils;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JwtUtils} 单元测试。
 * <p>
 * ⚠️ 这里不用 {@code @SpringBootTest}：
 * 原来的版本会启动整个 Spring 容器，连带要求 MySQL 和 Redis 可用 ——
 * 结果是"测一个纯工具类却要外部服务"，在 CI 里必然失败。
 * <p>
 * 工具类应该只依赖它自己：用 {@link ReflectionTestUtils} 直接把配置字段填进去即可。
 * <b>能做成纯单元测试的，就不要做成集成测试</b> —— 快、稳、不受环境影响。
 */
class JwtUtilsTest {

    /**
     * 测试专用密钥，64 个 ASCII 字符 = 64 字节。
     * <p>
     * ⚠️ 必须是 64 字节：JJWT 会按密钥字节数推断算法，
     * 32 字节 → HS256、64 字节 → HS512。
     * 用真实配置的长度才能覆盖真实算法路径。
     */
    private static final String TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    /** 2 小时 */
    private static final long TEST_EXPIRATION = 7_200_000L;

    private JwtUtils jwtUtils;

    @BeforeEach
    void setUp() {
        jwtUtils = new JwtUtils();
        ReflectionTestUtils.setField(jwtUtils, "secret", TEST_SECRET);
        ReflectionTestUtils.setField(jwtUtils, "expiration", TEST_EXPIRATION);
    }

    @Test
    @DisplayName("签发 token 然后解析，各字段都对得上")
    void 签发并解析() {
        String token = jwtUtils.generateToken(1L, "admin", "admin", 7);

        // 结构校验：JWT 必须是三段，用点分隔
        assertEquals(3, token.split("\\.").length,
                "JWT 应该由 header.payload.signature 三段组成");

        Claims claims = jwtUtils.getClaimsFromToken(token);
        assertEquals("admin", claims.getSubject(), "sub 应该是用户名");
        assertEquals(1L, jwtUtils.getUserIdFromToken(token), "userId 应该是 1");
        assertEquals("admin", jwtUtils.getRoleFromToken(token), "role 应该是 admin");
        assertEquals(7, jwtUtils.getTokenVersionFromToken(token), "令牌版本号应该原样带出来");

        assertFalse(jwtUtils.isTokenExpired(token), "刚签发的 token 不应该过期");
    }

    @Test
    @DisplayName("tokenVersion 传 null 时按 0 处理（避免 payload 里出现 null）")
    void 版本号null按0处理() {
        String token = jwtUtils.generateToken(1L, "testuser", "user", null);
        assertEquals(0, jwtUtils.getTokenVersionFromToken(token));
    }

    @Test
    @DisplayName("⚠️ 没有 tv 声明的老 token 解析出 null —— 调用方必须按“已失效”处理")
    void 老token没有版本号时返回null() {
        // 模拟：本功能上线之前签发的 token（payload 里没有 tv）
        String oldStyleToken = Jwts.builder()
                .subject("testuser")
                .claim("userId", 1L)
                .claim("role", "user")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + TEST_EXPIRATION))
                .signWith(Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        // 验签能通过（它确实是我们签发的），但版本号缺失
        assertNull(jwtUtils.getTokenVersionFromToken(oldStyleToken),
                "老 token 没有 tv 声明，必须解析为 null，由调用方判定为失效并要求重新登录");
    }

    @Test
    @DisplayName("篡改 payload 后必须验签失败（JWT 的核心安全属性）")
    void 篡改后验签失败() {
        String token = jwtUtils.generateToken(1L, "admin", "user", 0);

        // 模拟攻击者：改动 payload 段后重新拼接
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "X" + "." + parts[2];

        assertThrows(Exception.class,
                () -> jwtUtils.getClaimsFromToken(tampered),
                "被篡改的 token 必须验签失败，否则 JWT 毫无安全性可言");
    }

    @Test
    @DisplayName("用别的密钥签发的 token 必须验签失败")
    void 密钥不匹配时验签失败() {
        // 手工用另一个密钥签一个 token，冒充别人的系统
        String fakeToken = Jwts.builder()
                .subject("hacker")
                .claim("userId", 999L)
                .claim("role", "admin")     // 想冒充 admin
                .claim("tv", 0)
                .signWith(Keys.hmacShaKeyFor(
                        "a-completely-different-secret-key-32b!!".getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThrows(Exception.class,
                () -> jwtUtils.getClaimsFromToken(fakeToken),
                "密钥不同就必须验签失败 —— 这正是密钥不能泄露的原因");
    }

    @Test
    @DisplayName("过期 token 会被判定为已过期")
    void 过期token判定为已过期() throws InterruptedException {
        // 把有效期设成 1 毫秒，签完立刻过期
        ReflectionTestUtils.setField(jwtUtils, "expiration", 1L);
        String token = jwtUtils.generateToken(1L, "testuser", "user", 0);

        Thread.sleep(20);

        // ⚠️ 注意：isTokenExpired 内部会解析 token，
        //    而 JJWT 在解析阶段就会对过期 token 抛 ExpiredJwtException。
        //    所以这里既可能拿到 true，也可能抛异常 —— 两者都代表"已失效"。
        boolean rejected;
        try {
            rejected = jwtUtils.isTokenExpired(token);
        } catch (Exception e) {
            rejected = true;
        }
        assertTrue(rejected, "过期 token 必须被拒绝");
    }
}
