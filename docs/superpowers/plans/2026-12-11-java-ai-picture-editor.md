# Java 版 AI 图片编辑器实施计划

> 分工按模块边界进行，测试优先，最终通过同一个浏览器入口整体验收。

**目标**　用 Java 后端和浏览器画布交付上传或文生图、手动编辑、多步 Agent 修图、历史与导出。

**架构**　以 Spring Boot 模块化单体运行 REST、Worker 和任务事件。PostgreSQL 保存可并发校验的项目版本与持久任务，私有对象存储保存图片。React 和 Konva 处理预览及交互。

**设计稿**　[Java 版 AI 图片编辑器设计](../specs/2026-12-11-java-ai-picture-editor-design.md)

## 全局约束

- 使用 Java 21、Spring Boot 4.1.x、Spring AI 2.0.x、PostgreSQL 17 及 Maven。界面使用 React、TypeScript 和 Konva。所有功能从 `/api/v1` 暴露，在同源部署下由 Spring Security 检查登录与写请求 CSRF。
- 每次画布变更传入 `baseRevision`，冲突为 `409`。版本不可变，撤销重做也推进 `revision`。所有资源查询限制在当前用户内。
- Agent 先保存、展示候选计划，确认后开始执行。手动模式和 Agent 统一通过工具注册表操作图层。
- 任务和进度须可重启恢复。事件通过 `lastEventSequence`、`after` 或 `Last-Event-ID` 补发。持久化供应商任务 ID，外部提交结果未知时禁止自动重发。
- Mock 模式支持离线验收。真实百炼联调使用测试账户。SAM、OCR、局部重绘和批处理留在设计稿后续范围。

## 任务与验证

### 1. 项目骨架、认证与基础设施

- [x] 建立 `backend/pom.xml`、`YulightApplication`、`application.yml`、Compose 配置和数据库迁移入口。验证 PostgreSQL 启动迁移和 `/api/v1/health`。
- [x] 定义共用错误结构 `code`、`message`、`traceId` 和可选 `details`。非登录请求返回 `401`，已登录但缺失 CSRF 的写请求返回 `403`。
- [x] 使用预置账号以及环境变量提供密码。实测 PostgreSQL 17 和本地私有素材存储。
- [ ] 用可用的 Docker 及 S3 环境校验容器启动和对象存储的真实读写。

### 2. 素材、画布、历史和 Java 工具

- [x] 在 `asset`、`editor`、`tool` 包实现上传、项目版本及历史，并验证跨用户读隔离、并发修订号冲突和撤销后的历史分支。
- [x] 连接素材存储、项目快照及 `ToolRegistry`。支持图层裁剪、旋转、移动、亮度和饱和度、重排和显隐。像素变换读取原始素材并保存输出素材引用。
- [x] 提供素材、项目、历史及工具描述的 REST 接口，并通过 PostgreSQL 集成测试验证项目锁和修订号约束。

### 3. 计划确认、执行与事件

- [x] 实现候选计划的工具、素材、参数和依赖检查，验证未确认的计划不修改画布，以及循环依赖和缺失依赖被拒绝。
- [x] 在 `agent`、`job`、`provider` 包实现 Mock Planner、计划确认、任务租约、结果提交和重试取消。按拓扑次序串行执行计划，验证重复提交、过期租约和待处理任务取消。
- [x] 实现运行快照和 SSE 服务。验证查询游标回放、`Last-Event-ID` 优先级以及界面丢弃旧进度。
- [ ] 补充双 Worker 进程同时重启、工作中取消、SSE 回放范围清理的独立故障测试。

### 4. 浏览器工作区

- [x] 在 `frontend/` 构建登录、上传、生图选图、Konva 画布、图层、工具表单和 Agent 计划卡片。浏览器从运行事件更新任务和版本。
- [x] 完成前后对比、历史导航及 PNG 导出。在 Edge 验证 Mock 生图、两步确认、撤销重做、导出和重新上传、旋转后画布仍有图像，以及刷新恢复。

### 5. 真实适配和交付验证

- [x] 接入 Spring AI 结构化规划和百炼异步生图。测试结构化响应、模型结果解析和下载地址约束，失败重试保留已知的任务 ID。
- [x] README 给出 Docker、源码和单 JAR 启动方式。Mock 模式无需模型密钥。
- [ ] 使用专用测试账号验证百炼真实文生图和千问规划，并补充供应商异常联调。
- [ ] 在独立存储环境验证进程中断后未登记对象的定时清理。

## 验证记录

- `mvn -f backend/pom.xml verify` 在 PostgreSQL 17.9 上完成 26 项测试，失败、错误和跳过均为 0。首次打包阶段遇到旧测试 JVM 占用目标文件，停掉该 JVM 后重新打包成功。
- `npm test` 通过 4 项，`npm run build` 成功。Edge 完成桌面端主流程和 390 像素宽度检查。
- 启动最终 JAR 后验证首页、前端 JavaScript 和数据库健康端点均返回 `200`。
- 真实百炼、真实 S3 和 Docker 容器启动尚未联调。
