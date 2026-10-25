package com.agentforge.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户实体，对应数据库 agentforge.user 表。
 *
 * 表结构（见 docs/setup/init_agentforge.sql）：
 *   id          BIGINT AUTO_INCREMENT
 *   username    VARCHAR(30)  NOT NULL UNIQUE
 *   password    VARCHAR(100) NOT NULL          存 BCrypt 哈希
 *   role        VARCHAR(20)  NOT NULL DEFAULT 'user'
 *   deleted     TINYINT      NOT NULL DEFAULT 0
 *   create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
 *   update_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE ...
 */
@Data  //Lombok自动生成getter/setter/toString/equals/hashCode
@TableName("user")  //指定表名
public class User {
    /**主键，对应数据库自增 id*/
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 账号 */
    private String username;

    /**
     * 密码（BCrypt 哈希，60 字符）。
     * ⚠️ 绝对不要把这个字段返回给前端
     * 危险写法
     * public User getUser(@PathVariable Long id) {
     *     return userMapper.selectById(id);   // User 里带着 password 哈希，直接序列化成 JSON！
     * }
     * Jackson 会把 password 字段一起序列化输出，前端就能看到密码哈希
     */
    private String password;

    /** 角色：user 普通用户 / admin 管理员 */
    private String role;

    /**
     * 令牌版本号：修改密码时 +1。
     * <p>
     * ⚠️ 它解决的是「改密码后旧 token 仍然有效」这个安全缺口：
     * 签发 token 时把当前版本号写进 payload（claim "tv"），
     * 每次请求校验 token 里的版本号是否等于库里的当前值 —— 不等就拒绝。
     * <p>
     * ⚠️ 为什么不用「把旧 token 加入黑名单」的方式：
     * 黑名单要求你知道"这个用户一共签发过多少 token"，而 JWT 是无状态的，
     * 服务端根本没记录。版本号只用一个整数就实现了"一次性作废该用户的全部 token"。
     * <p>
     * ⚠️ 为什么加在 user 表而不是单独建表：
     * 它是"用户的一个属性"，一对一，加列最简单。
     */
    private Integer tokenVersion;

    /**
     * 逻辑删除标记：0 未删除 / 1 已删除。
     *
     * @TableLogic 让 MyBatis-Plus 自动改写 SQL：
     *   deleteById(5)   →  UPDATE user SET deleted=1 WHERE id=5
     *   selectById(5)   →  SELECT ... WHERE id=5 AND deleted=0
     */
    @TableLogic
    private Integer deleted;

    /**
     * 创建时间，插入时自动填充（由 MyMetaObjectHandler 实现）。
     * ⚠️ 需要配合一个实现了 MetaObjectHandler 的 Bean 才会生效，
     *    这个类我们后面会写（config/MyMetaObjectHandler.java）。
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 更新时间，插入和更新时都自动填充 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}