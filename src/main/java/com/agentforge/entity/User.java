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