# agent-forge

AI 智能体平台（开发中）

一个基于 Spring Boot 3 的智能体平台，目标是把「工具注册与编排」「多轮对话记忆」
「流式输出」这些 Agent 能力做成可复用的基础设施。

> 当前进度：**第 1 步（用户体系 + 认证）已完成**

## 技术栈

| 层 | 选型 | 版本 |
|---|---|---|
| 框架 | Spring Boot | 3.2.5 |
| 语言 | Java | 17 |
| 持久层 | MyBatis-Plus | 3.5.8 |
| 数据库 | MySQL | 8.0 |
| 缓存 | Redis | 8.x |
| 安全 | Spring Security + JJWT | 6.2 / 0.12.5 |
| 接口文档 | springdoc-openapi | 2.5.0 |

## 快速开始

### 前置条件

- JDK 17
- MySQL 8.0+
- Redis（本地 6379）

### 1. 建库建表

用 root 执行建表脚本（含最小权限账号的创建）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < docs/setup/init_agentforge.sql
```

### 2. 配置本地凭据

在项目根目录创建 `.env`（**该文件已在 `.gitignore` 中，不会提交**）：

```properties
DB_PASSWORD=<REDACTED>
JWT_SECRET=<REDACTED>
```

JWT 密钥生成方式：

```powershell
-join ((1..32) | ForEach-Object { '{0:x2}' -f (Get-Random -Max 256) })
```

`application.yaml` 通过 `spring.config.import` 自动加载这个文件。

### 3. 启动

```bash
./mvnw spring-boot:run
```

访问接口文档：http://localhost:8081/swagger-ui.html

## 接口清单（第 1 步）

| 方法 | 路径 | 说明 | 需要登录 |
|---|---|---|---|
| POST | `/auth/register` | 注册 | 否 |
| POST | `/auth/login` | 登录，返回 JWT | 否 |
| GET | `/auth/me` | 查询当前登录用户 | **是** |
| POST | `/auth/logout` | 登出（token 加入黑名单） | **是** |

## 架构说明

```
controller/    接口层：参数校验、组装响应
service/       业务层：查重、加密、密码比对
mapper/        数据层：MyBatis-Plus
entity/        实体：与数据库表一一对应
dto/           请求/响应对象（不直接把实体返给前端）
filter/        JWT 认证过滤器
security/      LoginUser（放入 SecurityContext 的 principal）
config/        Security / Redis / MyBatis-Plus 配置
common/        统一返回体、业务异常、全局异常处理
constant/      白名单等常量
utils/         JWT 工具类
```

### 认证流程

```
登录 → 签发 JWT（HS512）
     → 前端存 token，后续请求带 Authorization: Bearer <token>
     → JwtAuthenticationFilter 验签 → 写入 SecurityContext
     → AuthorizationFilter 读取身份 + SecurityConfig 的规则 → 放行 / 401 / 403
```

### 关键设计

- **无状态认证**：JWT 放在 `Authorization` 头，服务端不存 Session，天然支持水平扩展
- **登出用 Redis 黑名单**：JWT 无法主动失效，登出时把 token 写入 Redis，
  TTL 设为 **token 剩余有效期**，到期自动清理
- **防用户名枚举**：登录失败时「用户不存在」和「密码错误」返回完全相同的提示与错误码
- **防提权**：角色由后端写死为 `user`，且数据库有 `CHECK` 约束兜底
- **异常分层**：客户端错误全部显式映射为 4xx，只有未预期异常才 500
  —— 保证监控里的 5xx 数量等于真实的服务端故障数
- **最小权限账号**：应用连接用的数据库账号只有 DML 权限，无 DDL 权限

## 安全说明

- 所有敏感配置（数据库密码、JWT 密钥）通过 `.env` 注入，**仓库内不含任何真实凭据**
- 密码用 BCrypt 加密存储（每次加密结果不同，内含随机盐）
- Redis 黑名单 key 的 TTL 与 token 剩余有效期对齐，不会无限堆积

## 已知限制

- **登录接口暂无限流**，可被暴力破解（计划：Redis 计数 + 失败锁定）
- **修改密码后旧 token 仍有效**，直到自然过期（计划：token 版本号机制）
- **无 refresh token**，access token 有效期 2 小时，攻击窗口偏长
- **密钥无法轮换**（计划：`kid` 声明 + 多密钥映射）
- 权限模型暂只有 `user` / `admin` 两种角色
- 逻辑删除后用户名不可复用（用户名仍被唯一索引占用）

## 后续计划

- [ ] 第 2 步：接入 Spring AI + DeepSeek，实现 Agent 对话接口
- [ ] 第 3 步：工具注册与编排机制
- [ ] 第 4 步：多轮对话记忆（会话持久化 + 上下文裁剪）
- [ ] 工程化：Docker Compose、CI、集成测试