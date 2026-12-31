# AI 面试复盘系统（后端）

自定义 SQL 统一维护在各业务模块的 `src/main/resources/mapper/*.xml`，Java Mapper 接口保留方法签名、参数绑定和注释，通用 CRUD 继续复用 `BaseMapper`。应用使用 `classpath*:mapper/**/*.xml` 扫描各模块的映射文件。

基于 Java 17、Spring Boot 3 的多模块服务。用户上传 PDF 简历并等待解析完成后，可绑定该简历上传面试录音。系统异步完成语音转写、问答识别和量表评分，保存可回放的转写、逐题证据与改进建议。

本仓库为后端工程；前端位于独立的 `AI_InterviewReview_front` 工程。本文以当前代码、`application.yml` 和 `sql/` 下的脚本为准。

## 主要功能

- **编辑面试信息**：用户可修改本人面试标题、公司、职位、行业、轮次、实际面试时间、类型和岗位 JD。只有职位名称或 JD 变化时自动复用转写重新分析，失败保留旧评分；面试类型仅用于分类展示，修改时只保存；无转写记录通过重试继续处理，处理中禁止编辑。

- **账号与权限**：注册、登录、资料和头像管理；JWT 认证、Redis Token 黑名单、数据库 RBAC，以及资源归属校验。
- **简历与面试**：PDF 简历异步解析、失败重试和复用；面试绑定解析成功的简历快照。录音支持 MP3/WAV，文件上限 2 GB，时长上限 2 小时。
- **异步复盘**：DashScope 文件转写保留时间戳和说话人编号；结合问答证据识别面试官与候选人，支持用户校正说话人角色。任务可查询进度、取消、重试或仅重新分析。
- **统一评分**：DeepSeek 文本模型识别问答、生成或复用标准答案量表，并逐项比对候选人回答。服务端计算单题分数和五维总分，保存引用证据、关键错误与改进建议。所有公司使用同一评分规则，不按公司规模分级，也不使用 `company_tier` 字段。
- **记录与社区**：面试和问题笔记；从面试问题发布面经快照，支持公开浏览、评论、点赞和整篇面经收藏。
- **管理功能**：用户、面试、面经和评论管理，统计与权限审计。

## 技术与模块

| 模块 | 职责 |
| --- | --- |
| `ai-common` | 公共响应、异常、常量、文件与安全工具，以及异步线程池配置 |
| `ai-auth` | 认证、用户资料、RBAC 和 Spring Security 配置；CORS 在此统一处理 |
| `ai-ai` | DeepSeek 文本客户端、DashScope 转写适配、音频处理与量表评分 |
| `ai-interview` | 简历、面试任务、复盘结果、笔记、面经与互动 |
| `ai-admin` | 管理接口、统计和审计查询 |
| `ai-web` | Spring Boot 启动入口、数据源装配与运行配置 |

主要依赖为 Spring Boot 3.5.15、Spring AI 1.1.8、Spring Security、MyBatis-Plus、Druid、MySQL、Redis 和 PDFBox。接口文档使用 Springdoc 与 Knife4j。

## 本地运行

### 1. 准备环境

需要 JDK 17、Maven 3.8+、MySQL 8+、Redis，以及可从命令行调用的 `ffmpeg` 和 `ffprobe`。录音上传时会用 `ffprobe` 检查时长；启用说话人分离时会用 `ffmpeg` 预处理音频。

### 2. 初始化数据库

新库依次执行 [`sql/schema.sql`](sql/schema.sql) 和 [`sql/data.sql`](sql/data.sql)。前者创建 `ai_interview` 数据库与当前表结构；后者写入角色、权限和 AI 配置种子数据。

在 Bash 或 Windows CMD 中：

```bash
mysql -u root -p < sql/schema.sql
mysql -u root -p < sql/data.sql
```

在 PowerShell 中也可登录 MySQL 客户端后执行 `source sql/schema.sql;` 和 `source sql/data.sql;`。

现有数据库升级时，先备份，再对照 `schema.sql` 迁移结构；本仓库没有历史增量迁移脚本。旧版 `interview.company_tier` 已从当前结构和评分流程移除，旧库若仍有该列，应在确认数据不再需要后删除。仅补齐种子数据时可重新执行 `data.sql`。

### 3. 配置环境变量

复制 [`.env.example`](.env.example) 为项目根目录的 `.env`，填写实际连接信息和密钥。开发环境可用 `cp .env.example .env`；PowerShell 可用 `Copy-Item .env.example .env`。`ai-web` 引入 `spring-dotenv`，启动时读取该文件；部署时也可使用系统环境变量。`.env` 已被 Git 忽略。

至少检查以下配置：

| 配置 | 用途 |
| --- | --- |
| `DB_*`、`REDIS_*` | MySQL 与 Redis 连接 |
| `JWT_SECRET` | JWT 签名 |
| `AI_CONFIG_ENCRYPTION_KEY` | 数据库 AI 密钥加密；32 字节随机值的 Base64 编码 |
| `RBAC_BOOTSTRAP_ADMIN_*` | 无有效权限管理者时创建初始管理员 |
| `DEEPSEEK_API_KEY` | 文本问答识别与评分 |
| `DASHSCOPE_API_KEY` | 语音转写 |
| `CORS_ALLOWED_ORIGINS` | 允许访问 API 的前端来源，多个值用逗号分隔 |

开发环境默认使用 `DASHSCOPE_ASR_FILE_SOURCE_MODE=TEMPORARY_UPLOAD`。改用 `SIGNED_PUBLIC_URL` 时，需要配置 DashScope 可访问的公网地址及签名密钥。模型配置可在管理端维护；当前 ASR 支持千问 Audio 3.1 和 Paraformer-v2，选择哪一个由配置决定，任务失败时不会自动跨模型切换。文本分析当前仅支持 DeepSeek。

### 4. 构建并启动

在仓库根目录运行：

```bash
mvn clean package
java -jar ai-web/target/ai-web-1.0.0-SNAPSHOT.jar
```

`mvn clean package` 会运行测试并打包。只运行测试可执行 `mvn test`。本地仓库路径使用本机 Maven 设置，也可通过 `-Dmaven.repo.local` 显式指定。

当前 Windows 开发机使用 Maven 3.8.4 和 `D:\Maven\repository`，可在 PowerShell 中执行：

```powershell
# 运行测试并打包
& 'D:\Maven\apache-maven-3.8.4\bin\mvn.cmd' '-Dmaven.repo.local=D:\Maven\repository' clean package

# 仅运行测试
& 'D:\Maven\apache-maven-3.8.4\bin\mvn.cmd' '-Dmaven.repo.local=D:\Maven\repository' test
```

其他开发环境应使用各自的 Maven 安装位置和本地仓库路径。

默认服务地址为 `http://localhost:8080`。开发环境接口文档为 `http://localhost:8080/swagger-ui.html`（Knife4j：`/doc.html`）；生产环境不会公开放行文档入口。上传文件默认保存在 `./uploads`，部署时应持久化该目录。

## 注册邮箱验证码

默认 `dev` 在终端输出验证码，`test` 使用不发信的测试发送器。生产必须显式启用 `prod`，只使用 SMTP；缺少配置时拒绝启动，即使同时启用 dev/test 也不回退。生产不输出验证码，不自动重发邮件。

QQ 邮箱需开启 SMTP 并获取授权码，在本地 `.env` 或部署密钥中填写：

```dotenv
MAIL_HOST=smtp.qq.com
MAIL_PORT=465
MAIL_USERNAME=你的完整QQ邮箱
MAIL_PASSWORD=QQ邮箱的SMTP授权码
MAIL_FROM=与MAIL_USERNAME相同的邮箱
MAIL_FROM_NAME=AI面试复盘系统
MAIL_SSL=true
MAIL_STARTTLS=false
```

授权码不提交 Git。TLS 保留证书和主机名校验，连接/读/写超时默认各 5 秒，可通过 `.env.example` 中 `MAIL_*_TIMEOUT_MS` 调整。生产启动：

```powershell
java -jar ai-web/target/ai-web-1.0.0-SNAPSHOT.jar --spring.profiles.active=prod
```

支持各服务商合法收件邮箱，邮箱去首尾空白并转小写。验证码为 6 位数字，第五次输错立即失效。发送成功并确认激活才替换旧码；发送失败保留旧码原有效期和错误次数。超时或激活结果不明确时提示手动重新获取，收到邮件不代表该码已生效。

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `REGISTRATION_CODE_TTL_SECONDS` | 300 | 有效期秒数 |
| `REGISTRATION_CODE_COOLDOWN_SECONDS` | 60 | 同邮箱冷却秒数，发送失败同样冷却 |
| `REGISTRATION_CODE_MAX_ERRORS` | 5 | 输错上限 |
| `REGISTRATION_EMAIL_DAILY_LIMIT` | 10 | 每邮箱每日发送尝试数 |
| `REGISTRATION_IP_HOURLY_LIMIT` | 20 | 每来源 IP 每小时发送尝试数 |
| `REGISTRATION_GLOBAL_DAILY_LIMIT` | 200 | 全系统每日发送尝试数 |
| `REGISTRATION_TRUSTED_PROXIES` | 空 | 可信代理 IP/CIDR，逗号分隔；默认忽略 X-Forwarded-For |

限额采用 Asia/Shanghai 自然日/小时，发送失败占用次数，限流拒绝不计数。代理需覆盖或正确追加来源地址，只将实际代理 IP 加入可信列表。Redis Lua 原子处理版本、占用、错误次数、冷却与配额，当前使用单机 Redis，不支持直接改用 Redis Cluster 跨槽执行。

用户名占用可更换用户名后使用原码；注册系统故障需重新获取。账号与默认 USER 角色在同一事务提交，前端再调用现有登录接口；JWT 规则不变。HTTP 429 表示限流，502 表示发送失败，503 表示结果未确认或服务不可用；前端读取 Retry-After 显示等待时间。

测试启动独立 Redis 和本地模拟 SMTP，不外发邮件、不清理应用 Redis。Windows 默认探测 `D:\Redis\redis-server-bin.exe`，其他环境可将 redis-server 放入 PATH，或设置 `REDIS_TEST_EXECUTABLE`。QQ 真实投递需配置授权码后，向你授权的收件邮箱验证收件、垃圾箱及验证码注册。

## 面试复盘与评分

```text
上传 PDF 简历 → 异步解析成功 → 选择 resumeId
                                  ↓
上传 MP3/WAV、岗位 JD 与面试信息 → 创建面试任务
                                  ↓
DashScope 转写 → 时间戳与 speakerId → 说话人角色识别
                                  ↓
DeepSeek 问答识别 → 生成或复用题目量表 → 回答证据逐项比对
                                  ↓
服务端计算分数 → 保存逐题结果、五维总分和改进建议
```

每题的量表要点有权重。服务端将“完全覆盖、基本覆盖、部分覆盖、缺失或错误”等比对结果换算为固定系数，按适用要点的权重计算 0～100 分；关键事实错误会将该题分数限制在 69 分以内。问答边界或说话人证据不足的题目不参与汇总。量表版本为 `rubric-v4`。

整体分数由五个维度加权计算：内容质量 25%、逻辑性 20%、表达能力 15%、专业度 25%、沟通能力 15%。题目的 `K1～K5` 知识深度、`C1～C5` 解题复杂度及映射出的 `L1～L5` 难度用于描述**题目要求**，与公司规模无关；具体规则见 [统一题目难度评价规范](md/统一题目难度评价规范.md)。

面试任务在独立线程池中执行。处理状态和阶段写入数据库，支持轮询、取消、失败重试、启动恢复和仅重做问答分析与评分；仅重新分析时复用已有转写，不重复调用 ASR。线程池由 `ai-common` 中的 `AsyncConfig` 配置。

## 主要接口

| 范围 | 路径 | 用途 |
| --- | --- | --- |
| 账号 | `/auth/**` | 注册、登录、资料、头像和密码 |
| 简历 | `/resumes/**` | 上传、查询、解析重试和隐藏 |
| 面试 | `/interviews/**` | 上传、列表、详情、状态、重试、取消、重评、回收站、说话人校正与笔记 |
| 面经 | `/interviews/{id}/publication`、`/experiences/**`、`/me/experiences/**` | 发布、浏览和本人管理 |
| 互动 | `/experiences/{id}/comments/**`、`/me/experience-favorites` | 面经收藏、评论与回复 |
| 文件 | `/files/**`、`/avatars/**`、`/asr-files/**` | 鉴权下载、头像读取及签名 ASR 文件访问 |
| AI 配置 | `/ai-configs/**` | 管理员查看、维护和测试模型配置 |
| 管理 | `/admin/**` | 用户、面试、面经、评论、统计及审计 |

具体请求字段、响应结构与权限要求以运行中的 OpenAPI 文档和控制器实现为准。除公开的认证入口、公开面经只读接口等少数路径外，接口需要认证；业务操作还会检查权限和资源归属。

## 相关文档

- [需求文档](md/AI面试复盘系统-需求文档.md)
- [数据库设计文档](md/AI面试复盘系统-数据库设计文档.md)
- [技术架构设计文档](md/AI面试复盘系统-技术架构设计文档.md)
- [统一题目难度评价规范](md/统一题目难度评价规范.md)
