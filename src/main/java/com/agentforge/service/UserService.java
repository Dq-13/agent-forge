package com.agentforge.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.agentforge.common.BusinessException;
import com.agentforge.entity.User;
import com.agentforge.mapper.UserMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 用户服务：注册、登录、查询。
 * <p>
 * ⚠️ 两个关键设计：
 * 1. 用构造器注入（不是 @Autowired 字段注入）—— 字段可 final，便于单测
 * 2. PasswordEncoder 从容器注入（不自己 new）—— 和 Spring Security 共用同一个实例
 */
@Service
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptService loginAttemptService;

    /**
     * 构造器注入。
     * <p>
     * 为什么不用 @Autowired 字段注入：
     * - 字段可以 final，编译器保证不被改
     * - 单元测试能直接 new UserService(mockMapper, mockEncoder, mockAttemptService)，不用起 Spring
     * - 若有循环依赖，启动时立刻报错，而不是运行到某个方法才炸
     */
    public UserService(UserMapper userMapper,
                       PasswordEncoder passwordEncoder,
                       LoginAttemptService loginAttemptService) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.loginAttemptService = loginAttemptService;
    }

    /**
     * 注册。
     *
     * @return 新用户的 id
     */
    public Long register(String username, String password) {
        // 1. 查重（为了给用户友好提示，不是为了保证正确性）
        QueryWrapper<User> wrapper = new QueryWrapper<>();
        wrapper.eq("username", username);
        if (userMapper.selectCount(wrapper) > 0) {
            throw new BusinessException(409, "用户名已存在");
        }

        // 2. 构造用户对象
        User user = new User();
        user.setUsername(username);

        // ⚠️ 必须加密后存库，绝不明文。
        //    BCrypt 每次加密同一个密码得到的结果都不同（内部带随机盐），
        //    所以不能用"密文是否相等"来判断密码，必须用 passwordEncoder.matches()。
        user.setPassword(passwordEncoder.encode(password));

        // ⚠️ 角色写死为 "user"，绝不从请求里取。
        //    如果这里写 user.setRole(request.getRole())，攻击者就能直接注册 admin 账号（提权漏洞）。
        user.setRole("user");

        // 第二层：捕获唯一索引冲突 —— 兜住查重漏掉的情况
        //   （并发 + 已删除用户名复用）
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            // 转成和查重一样的对外表现
            throw new BusinessException(409, "用户名已存在");
        }
        return user.getId();
    }

    /**
     * 登录校验。
     *
     * @return 校验通过的用户对象（含 id、username、role）
     */
    public User login(String username, String password) {
        // 0. ⚠️ 先查是否被锁定 —— 必须放在最前面
        //
        //    为什么不能放到密码校验之后：
        //    BCrypt 一次校验约 50~100ms（这正是它防爆破的本钱）。
        //    如果锁定期间还允许执行到这里，攻击者就找到了一个
        //    "用登录接口打我们 CPU" 的免费压力测试入口。
        //    放在最前面，被锁定后连数据库都不查、BCrypt 也不算。
        loginAttemptService.checkNotLocked(username);

        // 1. 按用户名查
        QueryWrapper<User> wrapper = new QueryWrapper<>();
        wrapper.eq("username", username);
        User user = userMapper.selectOne(wrapper);

        // 2. ⚠️ 查不到 和 密码不匹配，必须返回完全相同的提示
        //
        //    为什么：防止「用户名枚举」攻击。
        //    如果分开提示：
        //      - 用户不存在 → "该用户不存在"
        //      - 密码错误   → "密码错误"
        //    攻击者就能用一个字典批量试探，通过错误信息的差异
        //    判断出"哪些用户名是真实存在的"，然后再针对这些账号做密码爆破。
        //    统一提示后，攻击者无法区分这两种情况。
        //
        //    ⚠️ 注意：失败计数对【两种失败都记】，这也是防枚举的一部分 ——
        //       如果只对"密码错误"计数，"用户不存在"就永远不计数，
        //       攻击者又能通过"是否被限流"反推出用户名是否存在。
        if (user == null) {
            loginAttemptService.onFailure(username);
            throw new BusinessException(401, "用户名或密码错误");
        }

        // 3. 校验密码
        //    matches(明文, 库里的哈希) —— BCrypt 会自动从哈希里取出盐来比对
        if (!passwordEncoder.matches(password, user.getPassword())) {
            loginAttemptService.onFailure(username);
            throw new BusinessException(401, "用户名或密码错误");
        }

        // 4. 登录成功 → 清空失败计数
        //    用户手滑几次后最终登进来了，说明他是账号主人，
        //    不该让旧账继续累积到下次把他锁住。
        loginAttemptService.onSuccess(username);

        return user;
    }

    /**
     * 按 id 查询用户 —— 供 /auth/me 鉴权探针使用。
     */
    public User getUserById(Long id) {
        User user = userMapper.selectById(id);
        if (user == null) {
            throw new BusinessException(404, "用户不存在");
        }
        return user;
    }
}