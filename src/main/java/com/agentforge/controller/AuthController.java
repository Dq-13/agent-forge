package com.agentforge.controller;

import com.agentforge.common.BusinessException;
import com.agentforge.common.Result;
import com.agentforge.dto.ChangePasswordRequest;
import com.agentforge.dto.LoginRequest;
import com.agentforge.dto.LoginResponse;
import com.agentforge.dto.RegisterRequest;
import com.agentforge.dto.UserInfoResponse;
import com.agentforge.entity.User;
import com.agentforge.security.LoginUser;
import com.agentforge.service.UserService;
import com.agentforge.utils.JwtUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * 认证接口：注册、登录、查询当前用户、登出。
 * <p>
 * 注册和登录在白名单里（无需 token），/me 和 /logout 需要带 token。
 */
@Slf4j
@Tag(name = "认证接口", description = "注册 / 登录 / 查询当前用户 / 登出")
@RestController
@RequestMapping("/auth")
public class AuthController {

    /** 登出黑名单的 Redis key 前缀，与 JwtAuthenticationFilter 里的检查保持一致 */
    private static final String BLACKLIST_KEY_PREFIX = "jwt:blacklist:";

    private final UserService userService;
    private final JwtUtils jwtUtils;
    private final RedisTemplate<String, Object> redisTemplate;

    /** 构造器注入 */
    public AuthController(UserService userService,
                          JwtUtils jwtUtils,
                          RedisTemplate<String, Object> redisTemplate) {
        this.userService = userService;
        this.jwtUtils = jwtUtils;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 注册。
     * <p>
     * ⚠️ RegisterRequest 里没有 role 字段 —— 角色由后端写死为 "user"，
     * 否则攻击者可以直接注册一个 admin 账号（提权漏洞）。
     */
    @Operation(summary = "用户注册", description = "注册成功后返回新用户 id，角色固定为 user")
    @PostMapping("/register")
    public Result<Long> register(@Valid @RequestBody RegisterRequest request) {
        Long userId = userService.register(request.getUsername(), request.getPassword());
        return Result.success("注册成功", userId);
    }

    /**
     * 登录。
     * <p>
     * ⚠️ 返回的是 LoginResponse 而不是 User 实体 ——
     * LoginResponse 里没有 password 字段，从类型上杜绝密码泄露。
     * <p>
     * ⚠️ new LoginResponse(...) 的参数顺序必须和字段声明顺序完全一致：
     * token, id, username, role
     * 如果把 token 和 username 写反了，编译器不会报错（都是 String），
     * 直到前端发现拿到的"token"其实是个用户名才会暴露。
     */
    @Operation(summary = "用户登录", description = "校验通过后签发 JWT，有效期 2 小时")
    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        // 1. 校验账号密码（失败会抛 BusinessException，由全局异常处理器转成 401）
        User user = userService.login(request.getUsername(), request.getPassword());

        // 2. 签发 token
        //    ⚠️ 第四个参数是令牌版本号：改密码时该值会 +1，
        //    于是之前签发的所有 token 在过滤器里校验失败，自动失效。
        String token = jwtUtils.generateToken(
                user.getId(), user.getUsername(), user.getRole(), user.getTokenVersion());

        // 3. 组装响应（不含密码）
        LoginResponse response = new LoginResponse(
                token,
                user.getId(),
                user.getUsername(),
                user.getRole()
        );
        return Result.success("登录成功", response);
    }

    /**
     * 查询当前登录用户 —— 鉴权探针。
     * <p>
     * 这个接口不在白名单里，所以：
     * - 不带 token     → 401 {"code":401,"message":"请先登录"}
     * - token 无效/过期 → 401
     * - token 有效      → 200 + 用户信息
     * <p>
     * 它是验证整条认证链路是否打通的最直接手段。
     */
    @Operation(summary = "查询当前登录用户", description = "需要带 Authorization: Bearer <token>")
    @GetMapping("/me")
    public Result<UserInfoResponse> me() {
        // 从 SecurityContext 取当前登录用户。
        // principal 里放的是 LoginUser（由 JwtAuthenticationFilter 写入）。
        //
        // ⚠️ 这里用 getPrincipal() 而不是 getDetails()：
        // getDetails() 返回 Object，需要 (Long) 强转 —— 类型关系没有任何编译期保证，
        // Filter 改了塞进去的类型，这里就会在运行时抛 ClassCastException。
        // 用 LoginUser 则类型明确，改错了编译就报错。
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();

        User user = userService.getUserById(loginUser.getUserId());

        UserInfoResponse info = new UserInfoResponse(
                user.getId(),
                user.getUsername(),
                user.getRole(),
                user.getCreateTime()
        );
        return Result.success(info);
    }

    /**
     * 登出。
     * <p>
     * JWT 是无状态的，服务端无法主动作废 token。所以这里采用
     * 「Redis 黑名单」方案：把当前 token 写进 Redis，
     * key 的 TTL 设成 token 的【剩余有效期】。
     * <p>
     * 之后 {@code JwtAuthenticationFilter} 每次校验 token 前都会先查这个 key，
     * 命中就直接判定为未登录（返回 401）。
     * <p>
     * TTL 用剩余有效期而不是固定值的好处：
     * token 自然过期后，黑名单记录也会自动消失，Redis 不会无限堆积。
     * <p>
     * ⚠️ 这个接口本身需要带有效 token 才能访问（不在白名单里），
     * 所以正常流程是：先登录拿 token → 带着它调登出。
     */
    @Operation(summary = "用户登出", description = "把当前 token 加入 Redis 黑名单，需要带 Authorization 头")
    @PostMapping("/logout")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        String token = extractToken(authHeader);

        // 计算剩余有效期；若已过期或无效，返回 0
        long remainMillis = jwtUtils.getRemainingValidity(token);

        if (remainMillis > 0) {
            redisTemplate.opsForValue().set(
                    BLACKLIST_KEY_PREFIX + token,
                    "1",
                    Duration.ofMillis(remainMillis)
            );
            log.info("token 已加入黑名单，剩余有效期 {} 毫秒", remainMillis);
        } else {
            // token 都过期了，就不需要进黑名单了 —— 它本来就无效
            log.debug("登出时 token 已过期，无需加入黑名单");
        }

        return Result.success("登出成功", null);
    }

    /**
     * 修改密码。
     * <p>
     * ⚠️ 修改成功后，该用户【之前签发的所有 token 立即失效】——
     * 包括当前这个正在用的 token。用户需要重新登录。
     * <p>
     * ⚠️ 为什么这是正确的行为（而不是"保持当前会话有效"）：
     * 改密码的典型动机就是"我怀疑账号被盗"。如果当前 token 还能继续用，
     * 攻击者手里那个 token 也可能还能用 —— 那这次改密码就没达到目的。
     * 代价是用户要重新登录一次，这个代价远小于"账号仍被入侵"。
     */
    @Operation(summary = "修改密码",
            description = "需要带 Authorization 头；成功后所有已签发的 token 都会失效，需重新登录")
    @PostMapping("/password")
    public Result<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        // 当前登录用户 —— 来自 token，不是客户端传的
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();

        userService.changePassword(loginUser.getUserId(),
                request.getOldPassword(), request.getNewPassword());

        log.info("密码已修改，该用户此前签发的 token 全部失效：userId={}", loginUser.getUserId());

        return Result.<Void>success(null);
    }

    /**
     * 从 Authorization 头里提取 token。
     * <p>
     * ⚠️ 这里做了两重防御，而不是直接 {@code authHeader.substring(7)}：
     * <ul>
     *   <li>{@code required = false} + 空值判断 —— 请求头缺失时不会 NPE</li>
     *   <li>前缀校验 —— 如果客户端传的是 {@code "abc123"}（没有 "Bearer " 前缀），
     *       直接 substring(7) 会抛 StringIndexOutOfBoundsException → 500</li>
     * </ul>
     * 这两种情况都应该是 400（请求有问题），而不是 500（服务器故障）。
     */
    private String extractToken(String authHeader) {
        final String bearerPrefix = "Bearer ";
        if (!StringUtils.hasText(authHeader) || !authHeader.startsWith(bearerPrefix)) {
            throw new BusinessException(400, "请求头缺少有效的 Authorization: Bearer <token>");
        }
        return authHeader.substring(bearerPrefix.length());
    }
}
