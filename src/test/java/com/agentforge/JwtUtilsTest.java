package com.agentforge;

import com.agentforge.utils.JwtUtils;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JwtUtils 的功能验证。
 *
 * ⚠️ @SpringBootTest 会真的启动 Spring 容器，
 *    所以需要 .env 里的 JWT_SECRET 能被读到（当前配置是好的）。
 */
@SpringBootTest
class JwtUtilsTest {

    @Autowired
    private JwtUtils jwtUtils;

    @Test
    @DisplayName("签发 token 然后解析，各字段都对得上")
    void 签发并解析() {
        // 1. 签发
        String token = jwtUtils.generateToken(1L, "admin", "admin");
        System.out.println("生成的 token = " + token);
        System.out.println("token 长度   = " + token.length());

        // 2. 结构校验：JWT 必须是三段，用点分隔
        assertEquals(3, token.split("\\.").length,
                "JWT 应该由 header.payload.signature 三段组成");

        // 3. 解析并逐项核对
        Claims claims = jwtUtils.getClaimsFromToken(token);
        assertEquals("admin", claims.getSubject(), "sub 应该是用户名");
        assertEquals(1L, jwtUtils.getUserIdFromToken(token), "userId 应该是 1");
        assertEquals("admin", jwtUtils.getRoleFromToken(token), "role 应该是 admin");

        // 4. 未过期
        assertFalse(jwtUtils.isTokenExpired(token), "刚签发的 token 不应该过期");
    }

    @Test
    @DisplayName("篡改 payload 后必须验签失败（JWT 的核心安全属性）")
    void 篡改后验签失败() {
        String token = jwtUtils.generateToken(1L, "admin", "user");

        // 模拟攻击者：把 role 从 user 改成 admin 后重新拼接
        // （真实攻击会更精细地改 Base64，但效果一样：签名一定对不上）
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "X" + "." + parts[2];

        // 关键断言：验签必须失败
        assertThrows(Exception.class,
                () -> jwtUtils.getClaimsFromToken(tampered),
                "被篡改的 token 必须验签失败，否则 JWT 毫无安全性可言");
    }

    @Test
    @DisplayName("用别的密钥签发的 token 必须验签失败")
    void 密钥不匹配时验签失败() {
        // 手工用另一个 32 字节密钥签一个 token，冒充别人的系统
        String fakeToken = io.jsonwebtoken.Jwts.builder()
                .subject("hacker")
                .claim("userId", 999L)
                .claim("role", "admin")     // 想冒充 admin
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        "a-completely-different-secret-key-32b!!".getBytes()))
                .compact();

        assertThrows(Exception.class,
                () -> jwtUtils.getClaimsFromToken(fakeToken),
                "密钥不同就必须验签失败 —— 这正是密钥不能泄露的原因");
    }
}