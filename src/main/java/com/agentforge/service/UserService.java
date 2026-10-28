package com.agentforge.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.agentforge.common.BusinessException;
import com.agentforge.entity.User;
import com.agentforge.mapper.UserMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    private final TokenVersionService tokenVersionService;

    /**
     * 「用户不存在」分支使用的假哈希。
     * <p>
     * ⚠️ 它唯一的用途是<b>消耗时间</b>，不用于校验任何密码。
     * 见 {@link #login} 里的说明：如果用户不存在时直接返回，
     * 响应会比"密码错误"快 50~100ms，攻击者拿秒表就能区分两种失败 ——
     * 这叫时间侧信道，提示文字统一了也照样泄露用户名是否存在。
     * <p>
     * ⚠️ 为什么在构造器里现场 {@code encode} 而不是硬编码一个哈希字符串：
     * 硬编码的哈希如果格式不合法（长度、salt 编码不对），BCrypt 会直接返回 false
     * 而不做真正的哈希计算 —— 那样"消耗时间"的目的就落空了，而且极难发现。
     * 现场生成保证格式与 cost 因子和真实密码完全一致。
     */
    private final String dummyPasswordHash;

    /**
     * 构造器注入。
     * <p>
     * 为什么不用 @Autowired 字段注入：
     * - 字段可以 final，编译器保证不被改
     * - 单元测试能直接 new UserService(...)，不用起 Spring
     * - 若有循环依赖，启动时立刻报错，而不是运行到某个方法才炸
     */
    public UserService(UserMapper userMapper,
                       PasswordEncoder passwordEncoder,
                       LoginAttemptService loginAttemptService,
                       TokenVersionService tokenVersionService) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.loginAttemptService = loginAttemptService;
        this.tokenVersionService = tokenVersionService;
        // 启动时算一次（约 50~100ms），之后复用
        this.dummyPasswordHash = passwordEncoder.encode("agent-forge-timing-equalizer");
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
            // ⚠️ 跑一次真实的 BCrypt 比对，让"用户不存在"和"密码错误"的耗时接近。
            //
            //    不这么做的后果：用户不存在时查库后立刻返回（约 2ms），
            //    密码错误时要跑 BCrypt（约 60ms）—— 差 30 倍，
            //    攻击者用响应时间就能判断用户名是否存在，提示文字统一也没用。
            //
            //    这里的结果一定为 false，所以不需要判断返回值。
            passwordEncoder.matches(password, dummyPasswordHash);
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
     * 修改密码。
     * <p>
     * ⚠️ 三个安全要点：
     * <ol>
     *   <li><b>必须校验原密码</b>：token 可能被盗，改密码这种敏感操作要再证明一次身份</li>
     *   <li><b>新密码不能和原密码相同</b>：否则"改密码"可以完全不改变安全性，
     *       而用户会误以为自己已经止损了</li>
     *   <li><b>密码和令牌版本号在同一条 SQL 里更新</b>：见 UserMapper 的注释 ——
     *       分成两步会出现"密码已改但旧 token 还有效"的危险中间态</li>
     * </ol>
     *
     * @param userId      当前登录用户（来自 token，不是客户端传的）
     * @param oldPassword 原密码
     * @param newPassword 新密码
     */
    @Transactional(rollbackFor = Exception.class)
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(404, "用户不存在");
        }

        // 1. 校验原密码
        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            // ⚠️ 提示写"原密码错误"而不是"密码错误"：
            //    这里是已登录用户的敏感操作，不是登录接口，不存在用户名枚举问题，
            //    明确的提示对用户体验更好。
            throw new BusinessException(401, "原密码错误");
        }

        // 2. 新密码不能与原密码相同
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            throw new BusinessException(400, "新密码不能与原密码相同");
        }

        // 3. 原子更新：改密码 + 版本号 +1（之前签发的所有 token 立刻失效）
        int updated = userMapper.updatePasswordAndBumpVersion(userId, passwordEncoder.encode(newPassword));
        if (updated != 1) {
            // 并发场景下用户可能刚被删除；走到这里说明状态已变，让用户重试
            throw new BusinessException(500, "修改密码失败，请稍后重试");
        }

        // 4. 删除版本号缓存 —— 下一次请求会从数据库读到新值
        //    ⚠️ 必须在数据库更新成功之后调用，否则会"删了又被旧值填充"
        tokenVersionService.invalidate(userId);

        // 5. ⚠️ 顺手清掉登录失败计数：
        //    用户刚证明了自己知道原密码，说明是本人，
        //    没必要让他继续背着历史失败的账（否则改完密码反而可能被锁住）。
        loginAttemptService.onSuccess(user.getUsername());
    }

    /**
     * 按 id 查询用户资料 —— 供 /auth/me 鉴权探针使用。
     * <p>
     * ⚠️ 为什么不用 {@code selectById}：
     * 调用方只需要 {@code id / username / role / createTime}，
     * 而 {@code selectById} 会把 {@code password} 哈希一起读出来 ——
     * 一个只读探针接口没有任何理由让密码哈希进入内存。
     * <p>
     * ⚠️ 返回的 {@link User} 是"部分字段"对象（只有查出来的那几列为非 null），
     * 不要拿它去做更新操作。这条约定必须写清楚，
     * 否则将来有人在这里 set 一个字段再 updateById，会把其它列覆盖成 null。
     */
    public User getUserById(Long id) {
        User user = userMapper.selectInfoById(id);
        if (user == null) {
            throw new BusinessException(404, "用户不存在");
        }
        return user;
    }
}