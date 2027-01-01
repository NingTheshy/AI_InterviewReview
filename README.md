# AI 面试复盘系统

#### 基于 Spring Boot、Spring AI 和 Vue 3 的面试复盘平台 · 后端工程

## 平台简介

AI 面试复盘系统面向面试后的记录、分析与交流。用户上传简历和面试录音，填写岗位 JD，系统自动完成语音转写、问答整理、参考答案生成和逐题评分，帮助用户回看回答中的问题并制定改进方向。

项目采用前后端分离架构，后端按认证、AI、面试业务和管理功能划分模块。文本分析使用 DeepSeek，录音识别通过 DashScope 接入千问 Audio 3.1 或 Paraformer-v2，模型能力统一接入 Spring AI。

- 围绕“准备简历 → 上传面试 → 自动分析 → 查看复盘 → 发布面经”组织业务。
- 保留录音、句子时间戳、说话人和回答证据，支持定位回听与角色校正。
- 评分结合题目要求、岗位 JD 和实际回答，由服务端校验并汇总分数。
- 私人复盘与公开面经分别管理，公开内容使用独立快照。

## 项目地址

| 项目 | 仓库 | 分支 |
| --- | --- | --- |
| 后端工程 | [AI_InterviewReview](https://github.com/NingTheshy/AI_InterviewReview) | `main` |
| 前端工程 | [AI_InterviewReview_front](https://github.com/NingTheshy/AI_InterviewReview_front) | `main` |

## 内置功能

1. **账号管理**：支持邮箱验证码注册、用户名或邮箱登录、修改密码和退出登录；开发环境输出验证码，生产环境通过 SMTP 发送真实邮件。
2. **个人资料**：维护昵称，上传本地 JPG/PNG 头像；服务端统一处理图片，未上传时使用默认头像。
3. **权限管理**：使用 JWT、Spring Security 和数据库 RBAC，按权限码判断操作能力，并校验资源归属；预置 USER、ADMIN 角色。
4. **简历管理**：上传 PDF 简历并异步解析，支持历史简历复用、失败重试和移除；每场面试绑定有效简历及正文快照。
5. **面试管理**：上传 MP3/WAV 录音，维护标题、公司、岗位、行业、轮次、实际面试时间、类型和岗位 JD，支持组合筛选与排序。
6. **语音转写**：保留原文、句子时间戳和说话人编号，区分面试官与应聘者，支持人工校正角色后重新分析。
7. **问答分析**：识别问题及连续追问，保留实际回答证据；根据题型生成技术或个性化参考答案。
8. **面试评分**：输出单题评分、五维总分、关键错误、答案差距和改进建议；证据不足的问题保留展示并排除计分。
9. **任务管理**：查询处理阶段与进度，取消任务，重试失败任务，恢复中断任务；重新分析时复用已有转写。
10. **复盘笔记**：保存面试总笔记和各题独立笔记，重新分析时尽量保留问题与用户内容的关联。
11. **回收站**：面试删除后保留 7 天，支持恢复及到期清理；简历库与面试采用独立生命周期。
12. **面经发布**：从面试中选题，预览后发布，可选择仅公开题目或同时公开 AI 标准答案，支持作者编辑、删除和重新发布。
13. **社区互动**：公开浏览面经，支持点赞、整篇面经收藏、多级评论与回复；用户可删除本人评论及其子回复。
14. **AI 配置**：管理模型端点、加密 API Key、连接测试和默认配置；数据库未填写密钥时回退读取对应环境配置。
15. **管理中心**：提供用户、原始面试、面经和评论管理，支持面经下架与重新上架、系统统计和操作审计。

## 演示图

截图由本项目当前前端页面生成，账号、面试、统计和模型状态均使用虚构演示数据。点击图片可查看原图。

### 用户端

| 账号登录 | 我的面试 |
| :---: | :---: |
| [![账号登录](md/images/demo/user-login.png)](md/images/demo/user-login.png) | [![我的面试](md/images/demo/user-interviews.png)](md/images/demo/user-interviews.png) |
| 上传面试与简历库 | 复盘报告与五维评分 |
| [![上传面试与简历库](md/images/demo/user-upload.png)](md/images/demo/user-upload.png) | [![复盘报告与五维评分](md/images/demo/user-report-overview.png)](md/images/demo/user-report-overview.png) |
| 逐题评分与回答证据 | 角色化转写与复盘笔记 |
| [![逐题评分与回答证据](md/images/demo/user-question-review.png)](md/images/demo/user-question-review.png) | [![角色化转写与复盘笔记](md/images/demo/user-transcript.png)](md/images/demo/user-transcript.png) |
| 经验广场 | 面经详情与参考答案 |
| [![经验广场](md/images/demo/user-experiences.png)](md/images/demo/user-experiences.png) | [![面经详情与参考答案](md/images/demo/user-experience-detail.png)](md/images/demo/user-experience-detail.png) |

### 管理员端

| 系统统计 | 用户管理 |
| :---: | :---: |
| [![系统统计](md/images/demo/admin-dashboard.png)](md/images/demo/admin-dashboard.png) | [![用户管理](md/images/demo/admin-users.png)](md/images/demo/admin-users.png) |
| 用户角色分配 | 面试管理 |
| [![用户角色分配](md/images/demo/admin-role-assignment.png)](md/images/demo/admin-role-assignment.png) | [![面试管理](md/images/demo/admin-interviews.png)](md/images/demo/admin-interviews.png) |
| 经验管理 | 评论管理 |
| [![经验管理](md/images/demo/admin-experiences.png)](md/images/demo/admin-experiences.png) | [![评论管理](md/images/demo/admin-comments.png)](md/images/demo/admin-comments.png) |
| AI 模型配置 | 操作审计日志 |
| [![AI 模型配置](md/images/demo/admin-ai-config.png)](md/images/demo/admin-ai-config.png) | [![操作审计日志](md/images/demo/admin-audit-logs.png)](md/images/demo/admin-audit-logs.png) |

## 技术选型

| 技术 | 版本或用途 |
| --- | --- |
| Java | JDK 17 |
| Spring Boot | 3.5.15，多模块应用 |
| Spring AI | 1.1.8，文本模型与转写模型适配 |
| Spring Security / JWT | 登录认证、接口授权与 Token 管理 |
| MyBatis-Plus / MyBatis XML | 3.5.5，数据访问与自定义 SQL |
| MySQL / Druid | 业务数据存储与数据库连接池 |
| Redis | 验证码、发送限额和 Token 黑名单 |
| PDFBox / FFmpeg / ffprobe | 简历解析、音频处理与真实时长校验 |
| Springdoc / Knife4j | OpenAPI 接口文档 |
| Spring Mail | 生产环境注册邮件发送 |

依赖版本以 [pom.xml](pom.xml) 为准。

## 项目结构

```text
AI_InterviewReview
├── ai-common       公共响应、异常、工具、常量与异步线程池
├── ai-auth         认证、用户资料、头像、RBAC 与邮件验证码
├── ai-ai           Spring AI 客户端、转写、音频处理与评分
├── ai-interview    简历、面试任务、报告、笔记、面经与互动
├── ai-admin        管理接口、统计与审计查询
├── ai-web          应用启动入口、数据源与环境配置
├── sql             schema.sql / data.sql
├── md              需求、架构、数据库与开发文档
├── .env.example    环境变量示例
└── pom.xml         Maven 父工程
```

业务自定义 SQL 位于各模块 `src/main/resources/mapper/`，Java Mapper 保留方法签名和参数绑定；通用 CRUD 复用 `BaseMapper`。

## 快速开始

### 1. 准备环境

安装 JDK 17、Maven 3.8+、MySQL 8+、Redis、FFmpeg 和 ffprobe，启动 MySQL 与 Redis。录音支持 MP3/WAV，最大 2 GB、最长 2 小时，上传时由 ffprobe 校验实际格式与时长。

### 2. 获取工程与初始化数据库

```bash
git clone https://github.com/NingTheshy/AI_InterviewReview.git
cd AI_InterviewReview
mysql -u root -p
```

在 MySQL 客户端中依次执行：

```sql
SOURCE sql/schema.sql;
SOURCE sql/data.sql;
```

`schema.sql` 创建 `ai_interview` 数据库及表结构，`data.sql` 写入角色、权限和模型配置种子数据，不包含真实 API Key。上述流程用于新库；已有数据库应先备份，再对照脚本调整结构。

### 3. 配置环境变量

首次运行时，将 [`.env.example`](.env.example) 复制为根目录 `.env`；已有 `.env` 时直接修改。应用通过 `spring-dotenv` 读取该文件，也支持系统环境变量。

| 配置 | 说明 |
| --- | --- |
| `DB_*`、`REDIS_*` | 数据库及 Redis 连接 |
| `JWT_SECRET` | 至少 32 字节的 JWT 签名密钥 |
| `AI_CONFIG_ENCRYPTION_KEY` | Base64 编码的 32 字节 AI 配置加密密钥 |
| `RBAC_BOOTSTRAP_ADMIN_*` | 初始管理员；系统没有有效权限管理者时使用 |
| `DEEPSEEK_API_KEY`、`DASHSCOPE_API_KEY` | 文本分析与语音识别密钥 |
| `CORS_ALLOWED_ORIGINS` | 允许访问 API 的前端地址 |
| `DASHSCOPE_ASR_FFMPEG_PATH` | FFmpeg 可执行文件路径，或使用系统 PATH |
| `MAIL_*` | 生产环境 SMTP 配置，详见下文 |

默认使用 `TEMPORARY_UPLOAD` 临时上传模式，无需 OSS 或公网应用地址。切换为 `SIGNED_PUBLIC_URL` 时，需另外配置 DashScope 可访问的公网地址和下载签名密钥。模型失败时不自动跨供应商或模型降级。

### 4. 构建与启动

在后端根目录执行：

```bash
mvn clean package
java -jar ai-web/target/ai-web-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev
```

本地 Windows 开发机使用指定 Maven 与仓库时，可将构建命令替换为：

```powershell
& 'D:\Maven\apache-maven-3.8.4\bin\mvn.cmd' '-Dmaven.repo.local=D:\Maven\repository' clean package
```

初始管理员信息取自 `.env` 中的 `RBAC_BOOTSTRAP_ADMIN_*`，不提供固定公共密码。上传文件默认保存在 `./uploads`，部署时应持久化该目录。

## 注册邮件与环境配置

| 环境 | 验证码发送方式 |
| --- | --- |
| `dev` | 控制台输出验证码，适合本地开发 |
| `test` | 测试发送器，不外发邮件 |
| `prod` | SMTP 真实发信，缺少必填邮件配置时拒绝启动 |

QQ 邮箱需开启 SMTP 并生成授权码，在本地 `.env` 中填写：

```dotenv
MAIL_HOST=smtp.qq.com
MAIL_PORT=465
MAIL_USERNAME=你的完整QQ邮箱
MAIL_PASSWORD=QQ邮箱SMTP授权码
MAIL_FROM=与MAIL_USERNAME相同的邮箱
MAIL_FROM_NAME=AI面试复盘系统
MAIL_SSL=true
MAIL_STARTTLS=false
```

生产运行使用 `--spring.profiles.active=prod`，或将 `.env` 中 `SPRING_PROFILES_ACTIVE` 设为 `prod` 并移除启动参数中的环境覆盖。连接、读取和写入超时默认各 5 秒；真实邮箱和授权码只保存在本地或部署密钥配置中。

验证码默认 6 位、5 分钟有效，同邮箱冷却 60 秒，第五次输错失效。发送限额为每邮箱每日 10 次、每 IP 每小时 20 次、全局每日 200 次，均可通过 `.env.example` 中的配置调整，按 Asia/Shanghai 自然日、自然小时计数。

发送成功并确认激活后旧码失效；发送失败保留仍有效的旧码，用户名冲突允许修改用户名后使用原码继续注册。HTTP 429 表示限流，502 表示发送失败，503 表示结果未确认或服务不可用，前端读取 `Retry-After` 显示等待时间。

默认使用直连 IP 限流；部署可信反向代理时，通过 `REGISTRATION_TRUSTED_PROXIES` 明确配置代理 IP/CIDR，并正确处理 `X-Forwarded-For`。验证码状态与配额使用 Redis Lua，当前按单机 Redis 设计。

## 复盘与评分说明

```text
上传简历并完成解析 → 上传录音与岗位 JD → 转写并区分说话人
                  → 整理问题与回答 → 生成参考答案 → 逐题评分与汇总
```

标准答案用于辅助理解题目要求，评分以题目要点与原回答证据为依据。后端校验要点权重并确定性计算分数，关键事实错误触发单题 69 分上限；证据不足的问题不参与总分。

五维评分权重为：内容质量 25%、逻辑性 20%、表达能力 15%、专业度 25%、沟通能力 15%。题目难度按知识深度与解题复杂度综合划分，具体见 [统一题目难度评价规范](md/统一题目难度评价规范.md)。

修改本人面试时，岗位或 JD 变化会按已有转写条件重新分析，失败保留旧评分；面试类型用于分类展示。已发布面经保存独立快照，原面试重评或删除不直接覆盖公开内容。

## 访问与验证

| 入口 | 默认地址 |
| --- | --- |
| 后端服务 | <http://localhost:8080> |
| Swagger UI | <http://localhost:8080/swagger-ui.html> |
| Knife4j | <http://localhost:8080/doc.html> |
| 前端页面 | <http://localhost:5173> |

接口文档入口在开发环境公开。业务接口按认证、权限码与资源归属进行授权，普通用户访问无权限的管理接口返回 HTTP 403。

```powershell
# 后端完整测试
& 'D:\Maven\apache-maven-3.8.4\bin\mvn.cmd' '-Dmaven.repo.local=D:\Maven\repository' test
```

注册测试启动独立 Redis 和本地模拟 SMTP，不外发邮件、不清理应用 Redis。Windows 默认探测 `D:\Redis\redis-server-bin.exe`，其他环境可将 `redis-server` 放入 PATH，或使用 `REDIS_TEST_EXECUTABLE` 指定可执行文件。

## 文档资料

- [需求文档](md/AI面试复盘系统-需求文档.md)
- [开发文档](md/AI面试复盘系统-开发文档.md)
- [技术架构设计](md/AI面试复盘系统-技术架构设计文档.md)
- [数据库设计](md/AI面试复盘系统-数据库设计文档.md)
- [代码注释规范](md/代码注释规范.md)
- [问题反馈](https://github.com/NingTheshy/AI_InterviewReview/issues)

README 组织方式参考 [RuoYi](https://github.com/yangzongzhuan/RuoYi)，功能与运行说明以本项目实现为准。
