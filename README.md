# agent-forge

AI 智能体平台（开发中）

一个基于 Spring Boot 3 的智能体平台，目标是把「工具注册与编排」「多轮对话记忆」
「流式输出」这些 Agent 能力做成可复用的基础设施。

> 当前进度：
> - ✅ **第 1 步（用户体系 + 认证）** —— 注册/登录/鉴权/登出 + 登录失败限流 + 令牌版本号（改密码后旧 token 立即失效）
> - ✅ **第 2 步（接入大模型 + 单轮/流式对话）** —— 同步、SSE 流式、token 用量记录
> - ✅ **第 3 步（工具注册与编排）** —— `@Tool` 注解 + 标记接口自动发现 + `ToolRegistry` + `ToolContext` 安全传参
> - 🚧 **第 4 步（多轮对话记忆）** —— MySQL 持久化 + 会话隔离 + 全量归档 + 会话列表/消息查询；上下文按 token 裁剪待做
> - 🚧 **第 5 步（工程化）** —— 单元测试 + Actuator 探活；Docker/CI 待补
> - 🚧 **第 6 步（安全加固）** —— 限流、令牌版本号已完成；refresh token 待做

## 文档

| 文档 | 内容 |
|---|---|
| [对话记忆模块说明](docs/memory-module.md) | 两张表的分工、类职责、关键取舍、已知限制与面试话术 |

## 已实现的工具

模型可以调用以下工具（`@Tool` 注解声明，`ToolRegistry` 自动收集）：

| 工具名 | 作用 | 需要的上下文 |
|---|---|---|
| `count_users` | 统计注册用户总数 | — |
| `who_am_i` | 查询当前登录用户自己的用户名与角色 | `userId`（由 `ToolContext` 从 token 传入，**模型不可见、不可伪造**） |
| `calculate` | 两个数的四则运算（避免模型算错） | — |

**加新工具只需三步**：新建类 → 加 `@Component` → 实现 `AgentTool` 标记接口 → 方法上加 `@Tool`。
**不需要改动 `ToolRegistry` 或任何已有代码。**

## 技术栈

| 层 | 选型 | 版本 |
|---|---|---|
| 框架 | Spring Boot | 3.5.15 |
| 语言 | Java | 17 |
| 持久层 | MyBatis-Plus | 3.5.17 |
| 数据库 | MySQL | 8.0 |
| 缓存 | Redis | 8.x |
| 安全 | Spring Security + JJWT | 6.5 / 0.12.5 |
| **大模型** | **Spring AI + DeepSeek** | **1.1.8 / deepseek-chat** |
| 接口文档 | springdoc-openapi | 2.9.1 |

> ⚠️ 版本联动关系：Spring AI 1.1.8 的 starter 硬依赖 Spring Boot 3.5.15，
> 所以 Boot 不能停留在 3.2.x。MyBatis-Plus 3.5.17 与 springdoc 2.9.1 同样面向 Boot 3.5.x。

## 快速开始

### 前置条件

- JDK 17
- MySQL 8.0+
- Redis（本地 6379）
- DeepSeek API Key（[platform.deepseek.com](https://platform.deepseek.com) 申请）

### 1. 建库建表

用 root 执行建表脚本（含最小权限账号的创建）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < docs/setup/init_agentforge.sql
```

再创建对话记忆表（Spring AI 的 ChatMemory 存储表）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < docs/setup/chat_memory_table.sql
```

> 💡 为什么这两张表要手动建、而不是让应用自动建：
> 应用连接用的账号 `agentforge_app` **只有 DML 权限，没有 DDL 权限**（最小权限原则）。
> 建表是运维动作，应用只负责读写数据。

### 2. 配置本地凭据

在项目根目录创建 `.env`（**该文件已在 `.gitignore` 中，不会提交**）：

```properties
# 数据库账号密码（对应 docs/setup/init_agentforge.sql 里创建的 agentforge_app）
DB_PASSWORD=请填入你的数据库密码

# JWT 签名密钥（至少 32 字节；64 个十六进制字符会被 JJWT 推断为 HS512）
JWT_SECRET=请填入你自己生成的密钥

# DeepSeek 大模型 API Key
DEEPSEEK_API_KEY=sk-请填入你自己的key
```

**JWT 密钥生成方式**（PowerShell）：

```powershell
-join ((1..32) | ForEach-Object { '{0:x2}' -f (Get-Random -Max 256) })
```

`application.yaml` 通过 `spring.config.import` 自动加载这个文件：

```yaml
spring:
  config:
    import: optional:file:.env[.properties]
```

> ⚠️ **三项都不给默认值**。未配置时启动会直接报 `Could not resolve placeholder 'xxx'`，
> 让配置问题在第一秒暴露，而不是静默地用错误凭据跑下去。

### 3. 启动

```bash
./mvnw spring-boot:run
```

访问接口文档：http://localhost:8081/swagger-ui.html

## 接口清单

### 认证（第 1 步）

| 方法 | 路径 | 说明 | 需要登录 |
|---|---|---|---|
| POST | `/auth/register` | 注册 | 否 |
| POST | `/auth/login` | 登录，返回 JWT（含令牌版本号） | 否 |
| GET | `/auth/me` | 查询当前登录用户 | **是** |
| POST | `/auth/logout` | 登出（token 加入黑名单） | **是** |
| POST | `/auth/password` | 修改密码（**成功后该用户所有旧 token 立即失效**） | **是** |

> ⚠️ 修改密码后需要重新登录 —— 这是有意的：改密码的常见动机就是"怀疑账号被盗"，
> 如果当前 token 还能继续用，攻击者手里那个也可能还能用，那次改密码就没达到目的。

### 智能体（第 2 / 4 步）

| 方法 | 路径 | 说明 | 需要登录 |
|---|---|---|---|
| POST | `/agent/chat` | 对话（带多轮记忆，同步返回） | **是** |
| POST | `/agent/chat/stream` | 对话（SSE 流式，逐字推送） | **是** |
| GET | `/agent/conversations` | 我的会话列表（分页，按最后活跃倒序） | **是** |
| GET | `/agent/conversations/{conversationId}/messages` | 某会话的消息列表（分页，按时间正序） | **是** |
| DELETE | `/agent/conversation/{conversationId}` | 删除会话（记忆 + 归档一起清） | **是** |

#### 同步对话

```json
{ "message": "我叫王小明，请记住这个名字" }
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "conversationId": "u1:196705627f634d70951acbd7aa67a0f0",
    "answer": "好的，王小明，我记住了。"
  }
}
```

**第二轮**：把上一轮返回的 `conversationId` 原样带上，模型就能看到之前的上下文。

```json
{ "message": "我叫什么名字？", "conversationId": "u1:196705627f634d70951acbd7aa67a0f0" }
```

```json
{ "code": 200, "data": { "conversationId": "u1:196705627f634d70951acbd7aa67a0f0", "answer": "你叫王小明。" } }
```

#### 流式对话（SSE）

```
POST /agent/chat/stream
Accept: text/event-stream
Body: { "message": "用三句话介绍你自己", "conversationId": "u1:..." }   // conversationId 可省略
```

响应是一串 SSE 事件，**逐字推送**：

```
event:meta
data:u1:3f2a9c1e5b7d4a8f9c0e1d2b3a4f5e6d       ← 第一个事件：会话 id

event:message
data:"你好"

event:message
data:"！"

event:message
data:"我是"                                    ← 持续到达，前端追加渲染
```

> ⚠️ **`data` 是 JSON 字符串（带引号）**，不是纯文本。
> 因为 SSE 的帧格式是一行一个 `data:` 字段，而模型输出里常有换行（markdown 列表、代码块），
> 直接发原文会把一个事件拆成多行、破坏帧结构。JSON 序列化后换行变成字面的 `\n`，始终安全。
> 前端用 `JSON.parse(event.data)` 取回原文。

用 curl 测试时必须加 `-N`（禁用缓冲），否则看不到逐字效果：

```bash
curl -N -X POST http://localhost:8081/agent/chat/stream \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream" \
  -H "Authorization: Bearer <token>" \
  -d '{"message":"用三句话介绍你自己"}'
```

**清理会话**：

```bash
curl -X DELETE http://localhost:8081/agent/conversation/u1:3f2a... \
  -H "Authorization: Bearer <token>"
```

## 架构说明

```
controller/    接口层：参数校验、组装响应、会话归属校验
service/       业务层：查重、加密、密码比对
mapper/        数据层：MyBatis-Plus
entity/        实体：与数据库表一一对应
dto/           请求/响应对象（不直接把实体返给前端）
filter/        JWT 认证过滤器
security/      LoginUser（放入 SecurityContext 的 principal）
config/        Security / Redis / MyBatis-Plus / Spring AI 配置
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

### 对话流程

```
POST /agent/chat  { message, conversationId? }
     ↓
① JwtAuthenticationFilter 验签 → LoginUser 放入 SecurityContext
     ↓
② AgentController
     ├─ 取当前用户 userId
     ├─ resolveConversationId()：
     │    没传 conversationId  → 生成 u{userId}:{uuid}（新会话）
     │    传了且前缀是自己的   → 沿用（多轮对话）
     │    传了但前缀不是自己的 → 403（防越权读别人的会话）
     ↓
③ ChatClient（已挂载 MessageChatMemoryAdvisor）
     ├─ 从 MySQL 的 SPRING_AI_CHAT_MEMORY 表读出该会话历史
     ├─ 把历史拼进 messages 数组（system → 历史 → 本次 user）
     ├─ 调 DeepSeek
     └─ 把本次 user 消息 + 模型回答写回表
     ↓
④ 返回 { conversationId, answer }
```

## 关键设计

### 认证与安全

- **无状态认证**：JWT 放在 `Authorization` 头，服务端不存 Session，天然支持水平扩展
- **登出用 Redis 黑名单**：JWT 无法主动失效，登出时把 token 写入 Redis，
  TTL 设为 **token 剩余有效期**，到期自动清理
- **防用户名枚举**：登录失败时「用户不存在」和「密码错误」返回完全相同的提示与错误码
- **防提权**：角色由后端写死为 `user`，且数据库有 `CHECK` 约束兜底
- **异常分层**：客户端错误全部显式映射为 4xx，只有未预期异常才 500
  —— 保证监控里的 5xx 数量等于真实的服务端故障数
- **最小权限账号**：应用连接用的数据库账号只有 DML 权限，无 DDL 权限

### 对话记忆

- **记忆存 MySQL 而非内存**：应用重启后会话历史不丢，多实例部署也能共享
- **会话按用户隔离**：`conversationId` 强制带 `u{userId}:` 前缀，服务端校验前缀，
  防止用户伪造他人的会话 id 读取别人的对话内容（越权）
- **记忆与对话历史的区别**：`ChatMemory` 只保留"当前上下文需要的"消息
  （默认 `MessageWindowChatMemory` 保留最近 20 条），
  它不是完整对话存档。完整历史需要另外建表

### 依赖外部服务

- **大模型调用失败映射为 503 而非 500**：DeepSeek 不可用属于外部依赖故障，
  不是本系统的 bug，不应污染 5xx 服务端故障监控。完整堆栈仍写入日志

## 安全说明

- 所有敏感配置（数据库密码、JWT 密钥、DeepSeek API Key）通过 `.env` 注入，
  **仓库内不含任何真实凭据**
- 密码用 BCrypt 加密存储（每次加密结果不同，内含随机盐）
- Redis 黑名单 key 的 TTL 与 token 剩余有效期对齐，不会无限堆积
- `.gitignore` 已排除 `.env`、`logs/`、`*.log`、`.idea/`、`target/`

## 已知限制

### 认证相关

- ~~登录接口无限流~~ —— **已解决**：Redis 按用户名计数，5 次失败锁 15 分钟，返回 429
- ~~修改密码后旧 token 仍有效~~ —— **已解决**：`user.token_version` + token 内 `tv` 声明，
  改密码时版本号 +1，该用户此前签发的 token 全部立即失效
- **无 refresh token**，access token 有效期 2 小时，被盗后攻击窗口仍偏长
- **限流只按用户名维度**：防不住"撞库换用户名"，也存在恶意锁定他人账号的风险
  （需补充按 IP 维度）
- **密钥无法轮换**（计划：`kid` 声明 + 多密钥映射）
- 权限模型暂只有 `user` / `admin` 两种角色
- 逻辑删除后用户名不可复用（用户名仍被唯一索引占用）
- **日志中仍打印完整 `conversationId`**（已识别为待脱敏项）

### 对话相关

- **上下文窗口是"最近 20 条消息"**（约 10 轮，见 `AiConfig.MEMORY_MAX_MESSAGES`），
  更早的内容会被静默丢弃。没有做摘要压缩或关键信息提取 ——
  用户问"10 轮之前说过什么"时模型答不出来
- **窗口按消息条数而非 token 数计算**：一条长消息可能顶几十条短消息，
  所以"20 条"对应的真实输入规模是不稳定的
- **token 用量只打日志，没有落库**：可以看到单次消耗，但无法做按用户/按时段的成本统计
- **JDBC 记忆存储不保存工具调用消息** —— 记忆里看不到"模型调过哪个工具"这一段
- **单条消息长度上限 4000 字符**，按字符数而非 token 数计算（中文约 1~2 token/字）
- **同一会话的并发请求没有串行化**：同一用户同时对同一个 conversationId 发两条消息，
  两条都可能读到同一份历史，写入顺序也不确定
- **工具全量注册**：所有工具每次都发给模型，工具变多后会显著增加输入 token
  并提高选错概率（`ToolRegistry.select(...)` 已预留按名筛选能力，尚未启用）
- **没有工具调用审计落库**：只有工具方法内的 `log.info`，没有 `tool_call_log` 表

### 工程化相关

- **单元测试覆盖 3 个 service + JwtUtils（约 30 个用例）**，但 Controller 层、过滤器、
  `TokenVersionService` 仍无测试
- 没有集成测试（可用 Testcontainers 起真实 MySQL / Redis）
- 没有 Docker / Docker Compose，本地依赖手工安装 MySQL / Redis
- 没有 CI（`.github/workflows/ci.yml` 已写但未提交）

## 后续计划

- [x] 第 1 步：用户体系与认证（含登录失败限流）
- [x] 第 2 步：接入大模型 + 单轮对话 + 流式输出（SSE）
- [x] 第 3 步：工具注册与编排（`@Tool` + 自动发现 + `ToolContext` 安全传参）
- [x] 第 4 步：对话记忆（MySQL 持久化 + 会话隔离 + 全量归档 + 会话列表/消息查询）
- [x] 第 5 步（部分）：单元测试 + Actuator 探活
- [x] 第 6 步（部分）：登录限流 + 令牌版本号（改密码后旧 token 失效）
- [ ] 工具调用审计落库（`tool_call_log` 表 + `ToolCallback` 包装器）
- [ ] 按场景筛选工具（启用 `ToolRegistry.select`）+ 工具权限
- [ ] 上下文窗口按 token 裁剪
- [ ] token 用量落库 + 统计接口
- [ ] 按 IP 维度的限流
- [ ] refresh token 机制
- [ ] 日志脱敏（`conversationId` 只打前 8 位）
- [ ] Docker Compose、CI、集成测试、推送到 GitHub
