package com.agentforge.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * JWT 工具类。
 * <p>
 * 职责只有两个：
 * 1. 签发 token —— 登录成功后调用
 * 2. 解析 token —— 过滤器里每次请求调用
 * <p>
 * ⚠️ 本类使用 JJWT 0.12.x 的 API，与网上大量 0.11.x 教程不兼容：
 * <p>
 * 操作        0.11.x（老教程）                              0.12.x（本项目）
 * --------    ----------------------------------------     ------------------------------------
 * 签名        signWith(key, SignatureAlgorithm.HS256)      signWith(key)
 * 解析        parser().setSigningKey(key)                  parser().verifyWith(key).build()
 * .parseClaimsJws(token)                        .parseSignedClaims(token)
 * 取内容      getBody()                                    getPayload()
 * 设过期      setExpiration(...)                           expiration(...)
 */
@Slf4j
@Component
public class JwtUtils {

    /**
     * 签名密钥。
     * <p>
     * 来源链路：.env（项目根目录，不进 Git）
     * → application.yaml 的 jwt.secret
     * → 这里
     * <p>
     * ⚠️ 没有写默认值（@Value 里没有 ":xxx"）。
     * 这样配置缺失时会直接启动失败，
     * 而不是静默地用一个弱密钥 —— 弱密钥意味着任何人都能伪造任意身份的 token。
     */
    @Value("${jwt.secret}")
    private String secret;

    /**
     * token 有效期（毫秒），来自 jwt.expiration，默认 2 小时
     */
    @Value("${jwt.expiration}")
    private Long expiration;

    /**
     * 启动时校验密钥长度。
     * <p>
     * ⚠️ 为什么必须有这一步：
     * JJWT 会【根据密钥字节数自动推断算法】—— 32 字节 → HS256、64 字节 → HS512。
     * 这意味着如果有人把密钥换成 32 个字符，算法会【静默降级】成 HS256，
     * 服务照常启动、日志毫无异常、但安全强度已经变了。
     * <p>
     * 这类"不报错、只是变弱"的问题最难发现。所以宁可在启动时就失败，
     * 也不允许运行在一个比预期弱的配置上 —— 与 {@code @Value} 不给默认值同一思路。
     */
    @PostConstruct
    void validateSecret() {
        int bytes = (secret == null) ? 0 : secret.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 64) {
            throw new IllegalStateException(
                    "JWT_SECRET 长度不足：当前 " + bytes + " 字节，HS512 要求至少 64 字节。"
                            + "请检查 .env 中的 JWT_SECRET（应为 64 个字符）。");
        }
        log.info("JWT 配置校验通过：密钥 {} 字节，签名算法 HS512", bytes);
    }

    /**
     * 把字符串密钥转成 HMAC-SHA 签名用的 SecretKey。
     * <p>
     * ⚠️ 算法由密钥【字节数】自动推断，不需要显式指定：
     * getBytes() 得到 32 字节 → JJWT 用 HS256
     * getBytes() 得到 48 字节 → HS384
     * getBytes() 得到 64 字节 → HS512        ← 我们是这个
     * <p>
     * 注意区分「字符个数」和「字节数」：
     * secret 是 64 个十六进制字符，getBytes(UTF_8) 得到的是 64 字节（不是 32 字节）。
     * 因为这里是把字符串本身当密钥用，没有做十六进制解码。
     * 所以 64 字节 ≥ HS512 要求的 64 字节，JJWT 选了 HS512。
     * <p>
     * ⚠️ 最短限制：HS256 要求密钥至少 32 字节，否则抛：
     * io.jsonwebtoken.security.WeakKeyException:
     * The signing key's size is xxx bits which is not secure enough for the HS256 algorithm.
     * <p>
     * 说明：这里每次调用都重新构造 key，是有意的简化 —— 实现简单、无状态。
     * 若要优化，可在字段里缓存一次（但注意 @Value 注入时机，需用 @PostConstruct）。
     */
    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 签发 token。
     *
     * @param userId       用户 id
     * @param username     用户名，放在标准声明 sub（subject）里
     * @param role         角色
     * @param tokenVersion 令牌版本号（改密码时 +1，旧 token 立即失效）；为 null 按 0 处理
     * @return 三段式 JWT 字符串
     */
    public String generateToken(Long userId, String username, String role, Integer tokenVersion) {
        Date now = new Date();
        Date expireDate = new Date(now.getTime() + expiration);
        // ⚠️ 版本号允许为 null：老数据/新建对象可能没赋值。
        //    统一按 0 处理，避免 payload 里出现 null 导致后续 get("tv", Integer.class) 拿不到值。
        int version = (tokenVersion == null) ? 0 : tokenVersion;

        return Jwts.builder()
                .subject(username)              // 标准声明 sub：主体
                .claim("userId", userId)        // 自定义声明
                .claim("role", role)            // 自定义声明
                .claim("tv", version)           // 自定义声明：令牌版本号，用于改密码后作废旧 token
                .issuedAt(now)                  // 标准声明 iat：签发时间
                .expiration(expireDate)         // 标准声明 exp：过期时间
                // ⚠️ 显式指定 HS512，不依赖"按密钥长度推断"：
                //    隐式推断的风险是可被静默降级（密钥变短 → 算法变弱，且没有任何报错）。
                //    显式指定后，密钥不足 64 字节会直接抛 WeakKeyException —— 启动即失败。
                .signWith(getSigningKey(), Jwts.SIG.HS512)
                .compact();                     // 压缩成最终字符串
    }

    /**
     * 解析 token，拿到全部声明。
     * <p>
     * ⚠️ 以下情况都会抛 RuntimeException，调用方必须 try-catch：
     * - 签名不匹配（token 被篡改，或用了别的密钥签发）
     * - 格式非法（不是三段式）
     * - token 已过期
     * 所以过滤器里必须捕获，不能让异常直接冒到用户那里变成 500。
     */
    public Claims getClaimsFromToken(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())     // 指定验签密钥
                .build()
                .parseSignedClaims(token)        // 解析并校验签名
                .getPayload();                   // 取 payload
    }

    /**
     * 取用户名（从标准声明 sub 里取）
     */
    public String getUsernameFromToken(String token) {
        return getClaimsFromToken(token).getSubject();
    }

    /**
     * 取用户 id。
     * <p>
     * ⚠️ 第二个参数必须传 Long.class，不要写 (Long) claims.get("userId")。
     * 原因：JSON 里的数字可能被反序列化成 Integer，
     * 直接强转 Long 会抛 ClassCastException。
     * JJWT 的 get(key, Class) 会做安全转换。
     */
    public Long getUserIdFromToken(String token) {
        return getClaimsFromToken(token).get("userId", Long.class);
    }

    /**
     * 取角色
     */
    public String getRoleFromToken(String token) {
        return getClaimsFromToken(token).get("role", String.class);
    }

    /**
     * 取令牌版本号（claim "tv"）。
     * <p>
     * ⚠️ 返回值可能为 null —— 在这个功能上线【之前】签发的 token 里没有 "tv"，
     * 调用方必须把 null 当作"版本不匹配"处理（即要求重新登录）。
     * 这是一次性的兼容代价：上线后旧 token 全部失效。
     */
    public Integer getTokenVersionFromToken(String token) {
        return getClaimsFromToken(token).get("tv", Integer.class);
    }

    /**
     * 判断 token 是否已过期
     */
    public Boolean isTokenExpired(String token) {
        // ⚠️ 修正前的实现是：
        //        return getClaimsFromToken(token).getExpiration().before(new Date());
        //    它有一个语义陷阱 —— JJWT 在解析阶段就会校验 exp，
        //    遇到过期 token 直接抛 ExpiredJwtException，那行 before() 根本执行不到。
        //    结果是：这个方法【永远不会返回 true】，只会返回 false 或者抛异常。
        //    叫 isTokenExpired 却在过期时抛异常，名字在说谎。
        //
        //    现在改成诚实语义：过期 → true；签名错/格式错 → 仍然抛异常（那不是"过期"，不该被吞）。
        try {
            getClaimsFromToken(token);      // 能解析成功 = 签名有效 且 未过期
            return false;
        } catch (ExpiredJwtException e) {
            return true;
        }
    }

    /**
     * 取过期时间 —— 登出时要用。
     * <p>
     * 用途：登出时把 token 加入 Redis 黑名单，TTL 设为「token 的剩余有效期」。
     * 这样黑名单记录会在 token 自然过期时自动清理，不会无限堆积。
     */
    public Date getExpirationFromToken(String token) {
        return getClaimsFromToken(token).getExpiration();
    }

    /**
     * 取 token 的剩余有效毫秒数 —— 给 Redis 黑名单设置 TTL 用。
     * <p>
     * 把「算剩余时间」放在工具类里而不是让 Controller 自己算，有三个好处：
     * 1. Controller 不用 import Date，也不用处理解析异常
     * 2. 边界逻辑集中一处：token 无效/已过期时统一返回 0，调用方只需判断 {@code > 0}
     * 3. 少一段「取 Date 再相减」的样板代码
     *
     * @return 剩余毫秒数；token 无效、被篡改或已过期时返回 0
     */
    public long getRemainingValidity(String token) {
        try {
            Date expirationDate = getClaimsFromToken(token).getExpiration();
            long remain = expirationDate.getTime() - System.currentTimeMillis();
            return Math.max(remain, 0L);
        } catch (Exception e) {
            // ⚠️ token 已过期时，JJWT 在解析阶段就抛 ExpiredJwtException，
            //    根本走不到相减那一步。所以这里必须兜底。
            log.debug("计算 token 剩余有效期失败（可能已过期）：{}", e.getMessage());
            return 0L;
        }
    }
}