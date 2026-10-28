package com.agentforge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agentforge.entity.User;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 用户 Mapper。
 * <p>
 * 继承 BaseMapper 就自动获得常用 CRUD：
 * insert / deleteById / updateById / selectById / selectList / selectCount / selectPage ...
 * <p>
 * ⚠️ 下面两个方法为什么不用 {@code updateById(entity)}：
 * 因为要做 {@code token_version = token_version + 1} 这种
 * <b>「基于当前值的自增」</b>。如果用 {@code updateById}，
 * 得先 {@code selectById} 读出旧值、+1、再写回 —— 这是典型的
 * 「先读后写」竞态：两个并发请求都读到 0，都写 1，最终只加了一次。
 * 交给数据库做 {@code SET token_version = token_version + 1} 才是原子的。
 */
public interface UserMapper extends BaseMapper<User> {

    /**
     * 修改密码，同时把令牌版本号 +1（让之前签发的 token 全部失效）。
     * <p>
     * ⚠️ 密码和版本号必须在【同一条 SQL】里更新：
     * 分两条的话，只要第二条失败，就会出现"密码已改但旧 token 还有效"的
     * 危险中间态 —— 而这恰恰是改密码最需要保证的时刻。
     * <p>
     * ⚠️ 显式带 {@code deleted = 0}：这是手写 SQL，MyBatis-Plus 的
     * {@code @TableLogic} 只会自动改写它自己生成的方法，不会改写这里的注解 SQL。
     *
     * @return 受影响行数。0 表示用户不存在或已逻辑删除
     */
    @Update("""
            UPDATE user
               SET password = #{password},
                   token_version = token_version + 1
             WHERE id = #{id}
               AND deleted = 0
            """)
    int updatePasswordAndBumpVersion(@Param("id") Long id,
                                     @Param("password") String password);

    /**
     * 只查询令牌版本号这一列。
     * <p>
     * ⚠️ 为什么不用 {@code selectById(id)}：
     * <ol>
     *   <li><b>这条查询的频率是"每个请求一次"</b>（缓存未命中时），
     *       是全项目最热的 SQL。查 8 列和查 1 列的网络传输与对象映射开销差一个量级</li>
     *   <li><b>不应该读密码哈希</b>：{@code selectById} 会把 {@code password} 一起查出来，
     *       哪怕只是读进内存后丢掉。高频路径上不该碰敏感字段</li>
     *   <li>语义明确：调用方一看就知道只需要一个整数</li>
     * </ol>
     * <p>
     * ⚠️ 必须手写 {@code deleted = 0}：这是注解 SQL，
     * MyBatis-Plus 的 {@code @TableLogic} 只会改写它自己生成的方法，不会改写这里。
     * <p>
     * ⚠️ 返回值可能为 null —— 用户不存在或已被逻辑删除时没有匹配行。
     * 调用方必须把 null 当作"认证失败"处理。
     */
    @Select("""
            SELECT token_version
              FROM user
             WHERE id = #{id}
               AND deleted = 0
            """)
    Integer selectTokenVersionById(@Param("id") Long id);

    /**
     * 只查询用户名和角色（供 who_am_i 工具使用）。
     * <p>
     * ⚠️ 为什么不用 {@code selectById}：
     * 该工具只需要 username 和 role，而 {@code selectById} 会把 password 哈希一起读出来。
     * 工具是"暴露给模型的能力"，调用方（模型）不可信 ——
     * 这条路径上不该让密码哈希进入内存。
     * <p>
     * ⚠️ 手写 SQL 必须显式带 {@code deleted = 0}（注解 SQL 不受 @TableLogic 改写）。
     * 返回值可能为 null（用户不存在或已逻辑删除）。
     */
    @Select("""
            SELECT username, role
              FROM user
             WHERE id = #{id}
               AND deleted = 0
            """)
    User selectProfileById(@Param("id") Long id);

    /**
     * 只查询"资料类"字段，供 /auth/me 使用。
     * <p>
     * ⚠️ 查出的列与 {@code UserInfoResponse} 的字段一一对应：
     * {@code id / username / role / create_time}。不含 {@code password} ——
     * 一个只读探针接口没有理由让密码哈希进入内存。
     * <p>
     * ⚠️ 手写 SQL 必须显式带 {@code deleted = 0}（注解 SQL 不受 @TableLogic 改写）。
     * <p>
     * ⚠️ 返回的是"部分字段"对象：只有查出来的列非 null。
     * 不要拿它做 {@code updateById} —— 未查询的列会被当作 null 覆盖掉。
     */
    @Select("""
            SELECT id, username, role, create_time
              FROM user
             WHERE id = #{id}
               AND deleted = 0
            """)
    User selectInfoById(@Param("id") Long id);

    /**
     * 只把令牌版本号 +1（用于"强制下线"这类场景，后续需要时使用）。
     */
    @Update("""
            UPDATE user
               SET token_version = token_version + 1
             WHERE id = #{id}
               AND deleted = 0
            """)
    int bumpTokenVersion(@Param("id") Long id);
}
