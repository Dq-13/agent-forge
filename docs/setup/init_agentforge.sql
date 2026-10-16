-- ============================================================
--  agent-forge 第 1 步：建库 + 建表 + 建应用账号
-- ------------------------------------------------------------
--  本文件不直接执行，由同目录的 setup_database.ps1 读取，
--  把下面三个占位符替换成真实值后执行：
--      CHANGE_ME_DB_NAME        → 数据库名（agentforge）
--      CHANGE_ME_APP_USER       → 应用账号（agentforge_app）
--      CHANGE_ME_APP_PASSWORD   → 应用账号密码
--
--  想手工执行也可以：先把三个占位符换成真值，然后用
--      mysql -uroot -p --default-character-set=utf8mb4 < init_agentforge.sql
--  ⚠️ --default-character-set=utf8mb4 不能省，否则中文注释会乱码
--  ⚠️ 本脚本含 DROP TABLE，会清空 user 表。第 1 步阶段无数据，可放心重复执行。
-- ============================================================

-- ------------------------------------------------------------
-- 1. 建库
-- ------------------------------------------------------------
CREATE DATABASE IF NOT EXISTS `CHANGE_ME_DB_NAME`
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

USE `CHANGE_ME_DB_NAME`;

-- ------------------------------------------------------------
-- 2. 建表
--
-- 设计决策（每条都有理由，面试会问）：
--
--   id BIGINT AUTO_INCREMENT
--     自增主键。InnoDB 按主键顺序物理存储，顺序插入不会页分裂。
--     用 BIGINT 不用 INT：INT 上限 21 亿，BIGINT 上限 922 亿亿，多占 4 字节换未来不用改表。
--     代价：id 可枚举（能猜出用户量、能遍历 /user/1 /user/2），且分库分表时需换雪花 ID。
--
--   username VARCHAR(30) NOT NULL UNIQUE
--     30 这个数字来自应用层的 @Size(max = 30)。
--     ⚠️ 列宽必须 >= 校验上限，否则 25 字符的用户名能通过校验却在 insert 时报
--        Data too long for column 'username'，被兜底成 500，很难排查。
--     UNIQUE 是最后一道防线：UserService 里的 selectCount 查重挡不住并发
--     （两个请求同时查重、都发现不存在、都插入）。唯一索引挡得住。
--
--   password VARCHAR(100) NOT NULL
--     存 BCrypt 哈希（固定 60 字符），绝不明文。
--     留 100 是为了以后换算法（如 Argon2 约 95 字符）不用改表结构。
--
--   role VARCHAR(20) + CHECK
--     不用 ENUM：ENUM 加新角色要 ALTER TABLE 重建（大表锁表），
--     且在非严格模式下插入枚举外的值会静默存成空字符串。
--     CHECK 让数据库成为最后一道防线：应用层已把 role 写死为 "user"（防提权），
--     万一以后加"改角色"接口漏了校验，CHECK 能拦住。
--     ⚠️ CHECK 只在 MySQL 8.0.16+ 才真正强制生效，低版本会解析但静默忽略。
--
--   deleted TINYINT DEFAULT 0 + @TableLogic
--     逻辑删除。deleteById 会变成 UPDATE ... SET deleted=1，查询自动加 deleted=0。
--     好处：可追溯、可恢复，且不会破坏其它表对该用户的引用。
--     ⚠️ 已知限制：逻辑删除后该 username 仍被唯一索引占用，同名用户无法重新注册。
--        本步接受此限制（多数管理系统如此）。若要支持复用，
--        可在注销时把用户名改写为 username_del_{id}。
--
--   create_time / update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
--     双保险：应用层 MyMetaObjectHandler 会填充，数据库层也有默认值。
--     这样即使绕过 MyBatis-Plus 写入（手写 SQL、数据迁移、Navicat 手工插数据），
--     审计字段也不会是 NULL —— 审计字段的意义就是"一定有值"。
--     用 DATETIME 不用 TIMESTAMP：TIMESTAMP 只到 2038 年，且会随时区转换。
-- ------------------------------------------------------------

DROP TABLE IF EXISTS `user`;

CREATE TABLE `user` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT              COMMENT '主键',
    `username`    VARCHAR(30)  NOT NULL                             COMMENT '账号（列宽与 @Size(max=30) 保持一致）',
    `password`    VARCHAR(100) NOT NULL                             COMMENT 'BCrypt 哈希（60字符），严禁存明文',
    `role`        VARCHAR(20)  NOT NULL DEFAULT 'user'              COMMENT '角色：user 普通用户 / admin 管理员',
    `deleted`     TINYINT      NOT NULL DEFAULT 0                   COMMENT '逻辑删除：0 未删除 / 1 已删除',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP   COMMENT '创建时间',
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
                                        ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    -- 唯一索引：防并发重复注册
    UNIQUE KEY `uk_username` (`username`),
    -- 普通索引：以后管理端按角色筛用户（SELECT * FROM user WHERE role='admin'）
    KEY `idx_role` (`role`),
    -- 检查约束：数据库层的角色白名单
    CONSTRAINT `chk_user_role` CHECK (`role` IN ('user', 'admin'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户表';

-- ------------------------------------------------------------
-- 3. 建应用账号 + 授权（最小权限）
--
-- 为什么要专用账号而不用 root：
--   1. 权限最小化 —— 只授 DML（增删改查），不授 DDL（建表改表删库）。
--      应用即使被注入，也破坏不了表结构。
--   2. 防手滑 —— 这个账号执行不了 DROP DATABASE。
--   3. 面试可讲 —— "我用最小权限账号连接数据库，DDL 与应用运行权限分离"。
--
-- ⚠️ 建库建表用的是 root，应用连接用的是这个账号 —— 这就是权限分离的意义。
-- ------------------------------------------------------------
CREATE USER IF NOT EXISTS 'CHANGE_ME_APP_USER'@'localhost'
    IDENTIFIED BY 'CHANGE_ME_APP_PASSWORD';

GRANT SELECT, INSERT, UPDATE, DELETE ON `CHANGE_ME_DB_NAME`.* TO 'CHANGE_ME_APP_USER'@'localhost';

FLUSH PRIVILEGES;

-- ------------------------------------------------------------
-- 验证（手工执行时可以跑这几条看结果）
-- ------------------------------------------------------------
-- SHOW CREATE TABLE `user`;
-- SELECT user, host FROM mysql.user WHERE user = 'CHANGE_ME_APP_USER';
-- SHOW GRANTS FOR 'CHANGE_ME_APP_USER'@'localhost';
--
-- 故意触发错误，验证约束真的生效（报错才是成功）：
-- INSERT INTO `user` (username, password, role) VALUES ('hacker', 'x', 'superadmin');
--   预期：ERROR 3819 Check constraint 'chk_user_role' is violated
-- INSERT INTO `user` (username, password) VALUES ('admin', 'x');
-- INSERT INTO `user` (username, password) VALUES ('admin', 'x');
--   预期：第二次 ERROR 1062 Duplicate entry 'admin' for key 'uk_username'
