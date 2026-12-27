# Wechat Lightning · 公众号草稿生成工作台

输入主题与摘要，系统以**异步任务**串联「通义千问（Qwen）文本与配图生成 → 微信公众号素材上传 → 草稿箱保存」，并把真实的持久化状态反馈给前端。

- **后端**：Spring Boot 3.5（Java 21）、Spring Data JPA、MySQL 8、Redis（可选）、jsoup、HttpComponents Client 5
- **前端**：Vue 3、TypeScript、Vite 7、lucide-vue-next
- **测试**：JUnit 5 / Mockito / Spring Boot Test、基于**真实 MySQL 8 的集成测试**、Playwright 浏览器 E2E

两种运行模式：

| 模式 | 开启方式 | 行为 |
|---|---|---|
| **DEMO（默认）** | `APP_DEMO_MODE=true`（不配置时也为 `true`） | 零外网、零密钥。本地模板 + 本地 SVG 生成文章，任务照常写入 MySQL 并推进异步状态；**不调用 Qwen / 微信，不伪造 `media_id`**，只生成本地草稿编号 `DEMO-000123` |
| **LIVE** | `APP_DEMO_MODE=false` + 凭据 | 真实调用 DashScope 与微信公众号 API；缺少凭据时任务明确 `FAILED`，**不会静默降级为 DEMO** |

![离线演示模式：真实异步状态与本地排版预览](docs/screenshots/demo-completed.png)

## 核心能力

- **真实异步任务，不是假进度**：`POST /api/articles/generate` 只负责受理并立即返回 `202 Accepted`；任务由有界线程池执行，前端每 700ms 轮询真实状态。进度只由持久化状态映射：`PENDING=10% → GENERATING=40% → UPLOADING=75% → SAVED=100%`，失败为 `FAILED`（进度 0）。
- **幂等与并发闸门**：前端为同一次提交生成 UUID `requestId`，失败重试（网络错误 / 5xx）复用同一个 key。相同 key + 相同主题/摘要的重复或并发请求只创建一条任务、只执行一次外部链路；同 key 换内容返回 `409`。容量 = 并发数 + 队列长度，满时在落库和调用外部 API 之前返回 `429`。
- **启动恢复**：应用启动时把上次进程遗留的 `PENDING / GENERATING / UPLOADING` 任务标记为 `FAILED` 并提示重新提交，避免永久卡死或重启后重复执行外部链路。
- **DEMO 契约**：演示任务不会获取 `access_token`、不会调用任何外部接口；`/api/system/wechat` 与 `/api/system/egress-ip` 在 DEMO 下直接短路返回，集成测试对“零外网”行为有断言。DEMO 任务只写 `local_draft_id`，`thumb_media_id` / `draft_media_id` 恒为空。
- **LIVE 适配**：Qwen 文本（OpenAI 兼容接口）与图片（同步或异步任务轮询）；微信 `access_token` 获取、接口/上传连通性预检、封面永久素材、正文图片上传、草稿保存。Redis 仅作为 token / 上传预检缓存，不可用时自动退回进程内缓存与单飞锁。
- **错误分类与日志脱敏**：识别公众号 IP 白名单 `40164`、HTTP 412 空响应体、网络 I/O 无响应头、DashScope 错误码与 IP 限制等，生成可读提示；HTTP 日志对 `access_token`、`secret`、OSS 签名 / AccessKey、Bearer 等做脱敏，错误信息在 API 响应层再次清洗。
- **内容安全**：服务端 HTML 白名单清洗（jsoup），保存/发往微信前与响应层各清洗一次；标题按字素簇截断到 ≤32 字符；正文同时限制字符数与 UTF-8 字节数；微信图床图片走同源代理（固定 host、禁重定向、短超时、5MB 流式上限、magic bytes 校验）；Qwen 返回的图片 URL 仅允许 HTTPS 的 `*.aliyuncs.com`。
- **访问控制**：默认只监听 `127.0.0.1`；可选共享密钥网关 `X-API-Key`（常量时间比较）；CORS 精确白名单；统一安全响应头。

## 架构

```mermaid
flowchart LR
    U["浏览器 · Vue 3 操作台"] -->|"POST /api/articles/generate<br/>+ requestId"| C[ArticleController]
    C --> W["ArticleWorkflowService<br/>幂等受理 + 容量闸门"]
    W --> DB[("MySQL · article_tasks")]
    W -->|"202 新建 / 200 幂等重放"| U
    W --> X["WorkflowExecutor<br/>有界线程池 (2 + 8)"]
    X --> R[ArticleTaskRunner]
    R -->|DEMO| D["DemoArticleGenerator<br/>本地模板 + /demo/*.svg"]
    R -->|LIVE| Q["QwenService<br/>文本 + 配图"]
    R -->|LIVE| WX["WechatService<br/>token / 素材 / 草稿"]
    R --> S["HtmlSanitizer<br/>jsoup 白名单 + 大小校验"]
    R --> DB
    U -->|"700ms 轮询 GET /api/articles/{id}"| C
    U -->|"预览微信图床图片"| P["ImageProxyController<br/>mmbiz 白名单 + 禁重定向 + 5MB"]
    WX <-->|"可选"| REDIS[("Redis<br/>access_token / 上传预检缓存")]
    WX --> WXAPI["微信公众平台 API"]
    Q --> QAPI["DashScope / 阿里云 OSS"]
```

状态机与关键约束：

```text
PENDING(10%) ──► GENERATING(40%) ──► UPLOADING(75%) ──► SAVED(100%)
     │                 │                    │
     └─────────────────┴────────────────────┴──► FAILED(0%) + errorMessage
```

- `SAVED` / `FAILED` 为终态；终端任务不会再次执行。
- 状态、HTML、`media_id`、`localDraftId` 都持久化在 `article_tasks`，前端刷新后从数据库恢复历史与选中项。
- `generationMode` 在任务**受理时**写入（`DEMO` / `LIVE`），执行时以任务自身模式为准，不在运行中切换。
- 启动恢复会把共享库中所有非终态任务置为 `FAILED`（见「已知限制」的单实例前提）。

### 幂等与并发

1. `ArticleWorkflowService.submit` 在进程内 `synchronized`，先按 `requestId` 查询已有任务；相同内容直接重放（HTTP 200，同一任务 ID），不同内容抛 `409`。
2. 并发窗口下由数据库 `request_id` 唯一索引兜底；唯一键冲突时读取胜出任务并走重放逻辑。
3. 通过容量预检后先落库 `PENDING`，再提交线程池；极小概率被线程池拒绝时把该任务标为 `FAILED` 并返回 `429`。
4. `WorkflowExecutor` 用自维护的 in-flight 计数（而非 `ThreadPoolExecutor` 的近似计数）判断容量，避免任务切换瞬间低估占用量。默认 `maxConcurrent=2`、`queueCapacity=8`，容量为 10。
5. 没有 `requestId` 的请求不做幂等，每次都会新建任务。

### LIVE 链路

`getAccessToken → verifyApiAccess（get_materialcount + 上传连通性预检）→ 生成封面并上传永久素材 → 生成正文 → 逐个渲染配图占位符（生成图片并上传正文图片）→ HTML 清洗与大小校验 → draft/add → SAVED`

- 正文图片占位符必须严格为 `{"image_description":"..."}`，最多 5 张；格式非法、超量、生成/上传失败都会让任务明确 `FAILED`，不会把原始 JSON 或坏占位符发给微信。
- 封面/正文图片在上传前会按微信限制压缩（封面 ≤1,900,000 字节，正文图 ≤950,000 字节，最长边 900px，JPEG）。
- 上传类请求（`add_material`、`uploadimg`）遇到可重试的网络 I/O 异常会重试 1 次；上传连通性预检与 `draft/add` 不做自动重试。
- Qwen 图片模型为 `qwen-image` / `qwen-image-plus` 时走异步任务 + 轮询；其余模型（默认 `qwen-image-2.0`）走同步接口。

## 代码地图

```text
WechatLightning/
├─ backend/
│  ├─ pom.xml
│  └─ src/
│     ├─ main/java/com/example/wechatlightning/
│     │  ├─ WechatLightningApplication.java
│     │  ├─ config/       AppProperties · CorsConfig · DashscopeProperties · DotenvEnvironmentPostProcessor
│     │  │                RestClientConfig · StorageProperties · WechatProperties · WorkflowProperties
│     │  ├─ controller/   ArticleController · ImageProxyController · SystemController
│     │  ├─ domain/       ArticleTask · ArticleStatus · GenerationMode
│     │  ├─ dto/          GenerateArticleRequest · ArticleTaskResponse · EgressIpResponse · WechatApiCheckResponse
│     │  ├─ exception/    GlobalExceptionHandler + 5 个业务异常
│     │  ├─ repository/   ArticleTaskRepository
│     │  ├─ security/     ApiKeyFilter
│     │  └─ service/      ArticleWorkflowService · ArticleTaskRunner · WorkflowExecutor · StartupRecoveryRunner
│     │                   DemoArticleGenerator · QwenService · WechatService · WechatImageService
│     │                   PlaceholderRenderer · HtmlSanitizer · TitleService · FileStorageService
│     │                   ImageProxyPolicy · UpstreamImageFetcher · ImageTypeDetector · QwenImageUrlPolicy
│     │                   HttpLogService · EgressIpService · ExternalServiceErrors · ExternalServiceException
│     ├─ main/resources/  application.yml · META-INF/spring.factories（注册 .env 后处理器）
│     └─ test/java/       14 个单元/控制器/Mock 测试类（97 个用例）+ 2 个 MySQL 集成测试类（6 个用例）
├─ frontend/
│  ├─ src/                App.vue · api.ts · styles.css · main.ts · env.d.ts
│  ├─ public/demo/        演示文章用 SVG（cover / insight / action / favicon）
│  ├─ e2e/                api-behavior.spec.ts · api-key.spec.ts · demo-workflow.spec.ts
│  ├─ playwright.config.ts · vite.config.ts · index.html · tsconfig*.json
│  └─ package.json · package-lock.json
├─ docs/screenshots/      3 张演示截图（E2E 运行时覆盖更新）
├─ .env.example
├─ .gitignore
└─ README.md
```

| 关注点 | 入口文件 |
|---|---|
| 任务受理、幂等重放、启动恢复 | `service/ArticleWorkflowService.java`、`service/StartupRecoveryRunner.java`、`repository/ArticleTaskRepository.java` |
| 有界线程池与容量 | `service/WorkflowExecutor.java`、`config/WorkflowProperties.java` |
| 状态机、DEMO / LIVE 执行 | `service/ArticleTaskRunner.java`、`service/DemoArticleGenerator.java` |
| Qwen 文本 / 图片 / 错误映射 | `service/QwenService.java`、`service/QwenImageUrlPolicy.java`、`service/ExternalServiceErrors.java` |
| 微信 token / 素材 / 草稿 / 图片预处理 | `service/WechatService.java`、`service/WechatImageService.java` |
| HTML 清洗、标题与配图契约 | `service/HtmlSanitizer.java`、`service/TitleService.java`、`service/PlaceholderRenderer.java`、`dto/ArticleTaskResponse.java` |
| 图片代理与 SSRF 防护 | `controller/ImageProxyController.java`、`service/ImageProxyPolicy.java`、`service/UpstreamImageFetcher.java`、`service/ImageTypeDetector.java` |
| 访问密钥、CORS、HTTP 客户端隔离 | `security/ApiKeyFilter.java`、`config/CorsConfig.java`、`config/RestClientConfig.java` |
| 健康检查、诊断、出口 IP | `controller/SystemController.java`、`service/EgressIpService.java` |
| 前端状态与轮询 | `frontend/src/App.vue`、`frontend/src/api.ts` |

## 快速开始

前置：**JDK 21、Maven 3.9+、Node.js 20.19+（或 22.12+，Vite 7 要求）、MySQL 8**。Redis 仅在线模式或健康检查需要，DEMO 模式没有 Redis 也能完成任务。

### 1. 建库与配置

```powershell
# 在 WechatLightning 根目录
mysql -u root -p --default-character-set=utf8mb4 -e "CREATE DATABASE IF NOT EXISTS wechat_lightning DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

Copy-Item .env.example .env
# 编辑 .env：至少填写本机 MySQL 口令 SPRING_DATASOURCE_PASSWORD，按需修改用户名 / URL。
# 模板默认 APP_DEMO_MODE=true，无需任何外部平台凭据。
```

- 表由 JPA 在首次启动时创建（`SPRING_JPA_DDL_AUTO=update`，默认表 `article_tasks`），不需要手工建表或初始化 SQL。
- 以上 `mysql` 命令假设 MySQL 客户端在 `PATH` 中；否则请替换为 MySQL 安装目录下 `bin/mysql` 的完整路径。
- 后端启动时自动读取**项目根目录**或 `backend/` 目录下的 `.env`（`DotenvEnvironmentPostProcessor`）；同名 Shell / 系统环境变量优先于 `.env`。
- `.env` 已被 `.gitignore` 排除，请勿提交任何真实凭据。

### 2. 启动后端

```powershell
cd backend
mvn spring-boot:run
# 或：mvn -DskipTests package
#     java -jar target/wechat-lightning-backend-0.2.0.jar
```

默认监听 `127.0.0.1:8080`。

### 3. 启动前端

```powershell
cd frontend
npm ci
npm run dev
```

打开 <http://127.0.0.1:5173>。Vite 开发服务器默认监听 `127.0.0.1:5173`，并将 `/api` 代理到 `http://127.0.0.1:8080`。

- 端口被占用时 Vite 会直接失败（`strictPort`）。可同时设置 `VITE_PORT` 与 `VITE_PROXY_TARGET`，例如后端用 8081：`$env:VITE_PORT='5175'; $env:VITE_PROXY_TARGET='http://127.0.0.1:8081'; npm run dev`。
- 页面加载后顶部显示「**离线演示模式 · 未上传到微信**」。填写主题（如「AI 的发展」）提交，可观察到 `已受理 → 生成中 → 上传中 → 已保存`、100% 只在 `SAVED` 出现、完成后可切换排版预览 / HTML 源码，刷新后历史与选中项保留。
- `/api/system/health` 会如实报告 `redis: DOWN`（若未启动 Redis），但不影响 DEMO 任务完成。

### 4. 开启在线模式（LIVE）

在 `.env` 中设置：

```dotenv
APP_DEMO_MODE=false
WECHAT_APPID=<公众号 AppID>
WECHAT_SECRET=<公众号 AppSecret>
DASHSCOPE_API_KEY=<DashScope API Key>
```

并建议同时启动 Redis（`127.0.0.1:6379`，或改 `SPRING_DATA_REDIS_*`）。微信公众平台需把服务器出口 IP 加入 IP 白名单，且公众号具备素材与草稿接口权限；Qwen 侧需有对应文本/图片模型权限。缺少凭据时，任务会被受理后异步置为 `FAILED` 并给出可读原因，前端会展示该错误。

可选访问密钥网关：设置非空 `APP_API_KEY` 后，除 `GET /api/system/health`、`GET /api/image-proxy` 与 `OPTIONS` 预检外，所有 `/api/**` 都要求 `X-API-Key`。前端会在收到 401 后提示输入，密钥仅保存在当前标签页的 `sessionStorage`；也可在构建期通过 `VITE_API_KEY` 注入。

## 配置

完整模板见 [`.env.example`](.env.example)。后端配置集中在 `backend/src/main/resources/application.yml`，均可用环境变量覆盖。

| 变量 | 默认值 | 说明 |
|---|---|---|
| `APP_DEMO_MODE` | `true`（yml 与模板一致） | `true` 离线演示；`false` 在线模式 |
| `APP_API_KEY` | 空 | 非空即启用 `X-API-Key` 网关（共享密钥，不是登录/RBAC） |
| `SERVER_ADDRESS` / `SERVER_PORT` | `127.0.0.1` / `8080` | 默认仅回环监听 |
| `APP_CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://127.0.0.1:5173,http://localhost:5175,http://127.0.0.1:5175,http://localhost:8088,http://127.0.0.1:8088` | 精确来源白名单，逗号分隔，不支持通配符 |
| `APP_WORKFLOW_MAX_CONCURRENT` / `APP_WORKFLOW_QUEUE_CAPACITY` | `2` / `8` | 同时执行数与排队上限；合计为容量，超出返回 429 |
| `APP_DEMO_STAGE_DELAY` | `1200ms` | 仅 DEMO：每个阶段的模拟延迟，便于观察真实轮询 |
| `APP_MAX_HTML_CHARS` / `APP_MAX_HTML_BYTES` | `100000` / `1000000` | 清洗前后正文的字符 / UTF-8 字节上限（LIVE 下超限任务 `FAILED`） |
| `DASHSCOPE_API_KEY` | 空 | LIVE 必填 |
| `DASHSCOPE_BASE_URL` | `https://dashscope.aliyuncs.com` | DashScope 端点 |
| `QWEN_TEXT_MODEL` | `qwen-plus` | 文本模型 |
| `QWEN_IMAGE_MODEL` | `qwen-image-2.0` | 图片模型；`qwen-image` / `qwen-image-plus` 使用异步任务轮询 |
| `QWEN_IMAGE_SIZE` | `1328*1328` | 生成图片尺寸 |
| `QWEN_HTTP_TIMEOUT` | `60s` | Qwen 客户端响应超时（连接超时固定 15s） |
| `QWEN_IMAGE_POLL_INTERVAL` / `QWEN_IMAGE_POLL_TIMEOUT` | `2s` / `180s` | 异步图片任务轮询间隔 / 总超时 |
| `WECHAT_APPID` / `WECHAT_SECRET` | 空 | LIVE 必填 |
| `SPRING_DATASOURCE_URL` | `jdbc:mysql://127.0.0.1:3306/wechat_lightning?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false` | MySQL 连接 |
| `SPRING_DATASOURCE_USERNAME` / `SPRING_DATASOURCE_PASSWORD` | `root` / 空 | MySQL 账号 / 口令 |
| `SPRING_DATASOURCE_POOL_SIZE` | `10` | Hikari 连接池上限（yml 中定义，模板未列出） |
| `SPRING_JPA_DDL_AUTO` | `update` | 表结构由 Hibernate 管理 |
| `SPRING_DATA_REDIS_HOST` / `SPRING_DATA_REDIS_PORT` / `SPRING_DATA_REDIS_TIMEOUT` | `127.0.0.1` / `6379` / `2s` | Redis（可选） |
| `GENERATED_IMAGES_DIR` / `HTTP_LOGS_DIR` | `generated_images` / `logs` | 生成图片与 HTTP 日志目录（相对后端进程工作目录，均已 gitignore） |

前端（Vite 进程环境变量，不需要写入 `.env`）：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `VITE_HOST` | `127.0.0.1` | 开发 / 预览服务器监听地址 |
| `VITE_PORT` | `5173` | 开发端口（`strictPort`） |
| `VITE_PROXY_TARGET` | `http://127.0.0.1:8080` | 开发代理 `/api` 的目标后端 |
| `VITE_PREVIEW_PORT` | `4173` | `npm run preview` 端口 |
| `VITE_API_BASE` | `/api` | 前端请求基础路径 |
| `VITE_API_KEY` | 空 | 构建期注入的访问密钥（优先级低于 sessionStorage） |

## API 摘要

| 方法与路径 | 说明 |
|---|---|
| `POST /api/articles/generate` | 请求体 `{ "topic": "必填，≤255 字符", "digest": "可选，≤160 字符，落库前截到 120", "requestId": "可选 UUID" }`。新建返回 **202** + 任务（通常 `PENDING`）；相同 `requestId` + 相同主题/摘要返回 **200** + 原任务；同 key 不同内容 **409**；UUID 非法 / 参数不合法 **400**；队列满 **429** 且不落库 |
| `GET /api/articles` | 任务历史，按 `createdAt` 倒序 |
| `GET /api/articles/{id}` | 查询真实状态、进度、清洗后的 `contentHtml`、`contentPreviewHtml`、错误信息、`generationMode`、`localDraftId` / `draftMediaId`；不存在 **404** |
| `GET /api/image-proxy?url=...` | 仅代理 `mmbiz.qpic.cn` 的 http(s) 图片供本地预览（标准端口、无 userinfo、URL ≤2048）。非法目标 **400**；上游失败 / 非 2xx / 重定向 / 非图片 / 超过 5MB **502**。响应类型取 magic bytes，带 `nosniff` 与 6 小时缓存 |
| `GET /api/system/health` | `ok`、`mode`、`demo`、`database`、`redis`、`apiKeyRequired` 等，可用于 readiness；数据库不可用返回 **503** |
| `GET /api/system/wechat` | LIVE：检查 `access_token`、素材接口与上传网关；DEMO：短路返回 `enabled=false, mode=DEMO` 与说明 |
| `GET /api/system/egress-ip` | LIVE：探测后端出口 IP（用于微信 IP 白名单排查）；DEMO：短路，不发任何外网请求 |

- 错误响应统一为 `{ "timestamp", "status", "error", "message" }`；未预期的异常只返回通用 500 文案，不泄露堆栈。
- 启用 `APP_API_KEY` 时，鉴权失败返回 `401` 及 `WWW-Authenticate: ApiKey realm="wechat-lightning"`；上述两个匿名端点和预检除外。
- `contentPreviewHtml` 仅把微信图床 `http(s)://mmbiz.qpic.cn/...` 的 `<img src>` 重写到 `/api/image-proxy?url=...`；`contentHtml` 保留原始（已清洗的）图片地址，用于查看源码与契约校验。

DEMO 完成态响应示例（仅列关键字段）：

```json
{
  "id": 1,
  "topic": "AI 的发展",
  "title": "AI 的发展",
  "status": "SAVED",
  "progress": 100,
  "generationMode": "DEMO",
  "localDraftId": "DEMO-000001",
  "contentHtml": "<h1>AI 的发展</h1>...<img src=\"/demo/cover.svg\" ...>",
  "errorMessage": null
}
```

`draftMediaId` / `thumbMediaId` 只在 LIVE 成功写入微信后出现；DEMO 永不写入这两个字段。

## 内容与安全契约

- **HTML 白名单**：仅保留 `h1`–`h4`、`p`、`strong`、`em`、`b`、`i`、`br`、`ul`、`ol`、`li`、`blockquote`、`section`、`span`、`img`、`hr`；`script/style/iframe/object/embed/svg/form/...` 等连同内容丢弃；未知标签只保留清洗后的子节点；所有 `on*` 属性、注释与非白名单属性被移除。
- **样式白名单**：文本仅允许 `text-indent:2em` 与 `text-align:left|center|right|justify`；图片仅允许 `max-width:100%`、`height:auto`、`display:block`；`!important` 会被剥离，不会进入输出。
- **图片来源**：`img.src` 仅允许 `mmbiz.qpic.cn` 的 http(s) 标准端口 URL（≤2048 字符、无 userinfo），或 `/demo/*.svg|png|jpg|jpeg|gif|webp`。其他图片节点直接移除。`alt` 去除尖括号并截到 120 字符。
- **双重清洗**：LIVE 正文在发往微信前清洗并校验大小，落库的是同一份清洗结果；响应层再次 `sanitize`，防止库中未清洗的数据绕过前端。XSS 主题已在 E2E 中做黑盒回归。
- **标题 / 摘要**：标题按字素簇（grapheme cluster）截断为单行且严格 ≤32 字符（含省略号），不会拆开代理对、ZWJ emoji、旗帜、变体选择符；摘要为空时使用默认文本，落库与发送前截到 120 字符。
- **正文大小**：清洗前后分别检查字符数与 UTF-8 字节数（默认 100,000 / 1,000,000），LIVE 超限任务 `FAILED` 且不会调用草稿接口。
- **图片代理 SSRF 防护**：固定 host 白名单与端口；独立 HttpClient 禁用重定向与 Cookie；3s 连接 / 10s 响应超时；先检查 `Content-Length` 再流式读取，超过 5MB 立即中止；要求上游 `Content-Type` 为 `image/*` 且内容通过 JPEG/PNG/GIF/WebP magic bytes 校验，SVG 不接受。
- **Qwen 图片下载**：只允许 `https`、`*.aliyuncs.com`、443 端口、无 userinfo、长度 ≤4096；流式读取上限 20MB；仅 JPEG/PNG/GIF/WebP；落盘文件名由 prompt 哈希 + 随机 UUID 构成，扩展名只取 magic bytes 结果。
- **访问控制**：默认回环监听；可选共享密钥使用 `MessageDigest.isEqual` 常量时间比较；CORS 精确来源、`allowCredentials=false`。统一设置 `X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer`。
- **凭据与日志**：`.env` 不入库；HTTP 日志（`logs/`）记录请求/响应预览前会脱敏查询参数与 JSON 中的 token、secret、OSS AccessKey、Signature、Bearer。生产环境仍应限制日志目录权限并设置保留周期。

## 测试

### 实测结果（2026-12-28）

环境：Windows、JDK 21.0.9、Maven 3.9.15、Node.js 24.14.0、MySQL 8.0.44、Redis 8.8.0、Google Chrome 159.0.8154.113。

| 验证项 | 命令 / 条件 | 结果 |
|---|---|---|
| 后端单元 / 控制器 / Mock 测试 | `cd backend && mvn test`（未设置 `WL_MYSQL_IT`） | **97 passed / 6 skipped**（共 103；6 个 MySQL 集成用例按设计跳过） |
| 后端全量 | `WL_MYSQL_IT=true` + 真实 MySQL 8 + Redis + 真实 HTTP / 线程池 | **103 passed**，0 failed / 0 errors / 0 skipped |
| 前端类型检查 + 生产构建 | `cd frontend && npm run build`（`vue-tsc --noEmit && vite build`） | 通过 |
| Playwright E2E | 真实 Chrome + 2 个 Vite 开发服务器 + 2 个 DEMO 后端（8081 无 key / 8082 启用 API Key）+ 独立 MySQL 库 | **3 passed × 2 轮**（32.1s / 34.3s） |
| 本地库重建 | `wechat_lightning` 重建，仅凭根目录 `.env` 与 yml 默认值启动 | `health: ok=true, mode=DEMO, database=UP, redis=UP`；`GET /api/articles` 返回 `[]`；`article_tasks` 存在且 0 行 |

后端用例分布：14 个单元/控制器/Mock 测试类共 97 个用例（`HtmlSanitizerTest` 16、`PlaceholderRendererTest` 12、`ArticleWorkflowServiceTest` 10、`ArticleTaskResponseTest` 9、`ImageProxyPolicyTest` 9、`TitleServiceTest` 9、`ApiKeyFilterTest` 7、`ArticleTaskRunnerTest` 7、`ImageProxyControllerTest` 5、`ExternalServiceErrorsTest` 4、`QwenImageUrlPolicyTest` 3、`FileStorageServiceTest` 2、`UpstreamImageFetcherTest` 2、`WorkflowExecutorTest` 2）；另有 2 个集成测试类共 6 个用例（`DemoWorkflowIntegrationTest` 5、`LiveModeFailureIntegrationTest` 1）。

### 运行后端测试

```powershell
# 1) 单元 / 控制器 / Mock 测试：不依赖 MySQL、Redis 或网络
cd backend
mvn test

# 2) 全量（含真实 MySQL 集成测试）：库名必须以 wechat_lightning_test 开头
mysql -u root -p --default-character-set=utf8mb4 -e "CREATE DATABASE IF NOT EXISTS wechat_lightning_test_github DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

$env:WL_MYSQL_IT='true'
$env:SPRING_DATASOURCE_URL='jdbc:mysql://127.0.0.1:3306/wechat_lightning_test_github?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false'
$env:SPRING_DATASOURCE_USERNAME='root'
$env:SPRING_DATASOURCE_PASSWORD='<your-mysql-password>'
mvn test
```

- 集成测试以 `ddl-auto=create-drop` 启动完整 Spring 上下文；`TestDatabaseGuard` 会拒绝任何库名不以 `wechat_lightning_test` 开头的 URL，避免误删业务表。**不要把 `SPRING_DATASOURCE_URL` 指向 `wechat_lightning`。**
- 集成测试类显式固定运行模式与凭据（DEMO、或强制清空凭据的 LIVE），不会触达真实 Qwen / 微信 API。
- 测试断言不依赖 Redis 是否在线；本次全量实测时启动了本地 Redis，health 用例显示 `redis=UP`。运行结束后可删除测试库。

### 运行 E2E

E2E 不自动启动服务，需要 2 个 DEMO 后端（一个无 API Key、一个启用 API Key）、2 个 Vite 开发服务器和各自独立的 MySQL 库，按下面 5 个终端执行；`playwright.config.ts` 默认 `baseURL=http://127.0.0.1:5175`。Playwright 使用本机已安装的 Chrome（`channel: 'chrome'`）。

```powershell
# 0) 准备两个 E2E 库（不会触碰 wechat_lightning）
mysql -u root -p --default-character-set=utf8mb4 -e "CREATE DATABASE IF NOT EXISTS wechat_lightning_e2e_github DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; CREATE DATABASE IF NOT EXISTS wechat_lightning_auth_e2e_github DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

# 构建后端 jar（在 backend 目录）
cd backend
mvn -DskipTests package

# 终端 A：在 backend 目录启动后端 8081（无 API Key，E2E_BASE_URL 对应）
$env:APP_DEMO_MODE='true'; $env:SERVER_PORT='8081'; $env:APP_API_KEY=''
$env:SPRING_DATASOURCE_URL='jdbc:mysql://127.0.0.1:3306/wechat_lightning_e2e_github?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false'
$env:SPRING_DATASOURCE_USERNAME='root'; $env:SPRING_DATASOURCE_PASSWORD='<your-mysql-password>'
java -jar target/wechat-lightning-backend-0.2.0.jar

# 终端 B：在 backend 目录启动后端 8082（启用 API Key，E2E_AUTH_BASE_URL 对应）
# 密钥用你自定的临时测试值，下面 APP_API_KEY 与 E2E_API_KEY 两处保持一致。
$env:APP_DEMO_MODE='true'; $env:SERVER_PORT='8082'; $env:APP_API_KEY='<e2e-test-key>'
$env:APP_CORS_ALLOWED_ORIGINS='http://127.0.0.1:5176'
$env:SPRING_DATASOURCE_URL='jdbc:mysql://127.0.0.1:3306/wechat_lightning_auth_e2e_github?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false'
$env:SPRING_DATASOURCE_USERNAME='root'; $env:SPRING_DATASOURCE_PASSWORD='<your-mysql-password>'
java -jar target/wechat-lightning-backend-0.2.0.jar

# 终端 C：在 frontend 目录启动前端 5175，代理到 8081
cd frontend
$env:VITE_PORT='5175'; $env:VITE_PROXY_TARGET='http://127.0.0.1:8081'; npm run dev

# 终端 D：在 frontend 目录启动前端 5176，代理到 8082
$env:VITE_PORT='5176'; $env:VITE_PROXY_TARGET='http://127.0.0.1:8082'; npm run dev

# 终端 E：在 frontend 目录运行 E2E
cd frontend
$env:E2E_BASE_URL='http://127.0.0.1:5175'
$env:E2E_AUTH_BASE_URL='http://127.0.0.1:5176'
$env:E2E_API_KEY='<e2e-test-key>'
npm run test:e2e
```

- 终端 B 的 `APP_CORS_ALLOWED_ORIGINS` 必须包含 `http://127.0.0.1:5176`：浏览器的同源 POST 会带 `Origin`，经 Vite 代理转发给后端后由 Spring CORS 校验；不配置会返回 403。默认白名单已覆盖 5175。
- 不设置 `E2E_AUTH_BASE_URL` / `E2E_API_KEY` 时，`api-key.spec.ts` 会按设计 `skip`；要跑满 3 条必须同时提供两者，且两个后端都处于 DEMO 模式（API Key 用例断言 `health.demo=true`）。
- E2E 会向两个 E2E 库写入任务，并覆盖更新 `docs/screenshots/` 下的 3 张截图；跑完后可删除上述两个库。
- 3 条用例覆盖：
  1. **离线演示主流程**（`demo-workflow.spec.ts`）：模式横幅 / 徽标 → 提交返回 202 且初始 `PENDING` → 轮询中观察到非终态、100% 只与 `SAVED` 同现 → `DEMO-xxxxxx` 编号与「未上传到微信」提示 → 3 张本地 SVG 配图加载成功 → HTML 源码切换且无脚本 → 第二篇 → 刷新后历史 / 选中项 / 预览保持 → 无 console error / pageerror / 5xx。
  2. **幂等与清洗**（`api-behavior.spec.ts`）：`requestId` 重放返回 200 且同一任务 ID；不同 payload 409；非法 UUID 400；完成后 `progress=100`、无 `media_id`、有 `/demo/cover.svg`；恶意主题清洗后不含可执行标签/事件属性并保留转义文本。
  3. **API Key 网关**（`api-key.spec.ts`）：无 / 错误 key 401、正确 key 200、健康检查匿名 200；UI 提示输入密钥、保存到 `sessionStorage` 后提交成功并完成 `SAVED`。

## 已知限制与边界

- **真实外部 API 未在本次验证中实际调用**：没有可用微信 / 通义凭据，因此 Qwen 生成、微信上传与草稿保存的真实成功链路只由 `ArticleTaskRunnerTest` 等单元测试以 Mock 覆盖；真实联调需要自备凭据、IP 白名单与接口权限。LIVE 缺凭据的失败路径已由真实 MySQL + HTTP 集成测试验证。
- **单实例前提**：受理互斥、in-flight 计数、启动恢复都以单实例设计。多实例共享同一 MySQL 时，`request_id` 唯一键仍能防重复落库，但启动恢复会把其他实例仍在执行的任务一并置为 `FAILED`；分布式锁 / 任务所有权未实现。
- **上传重试的极端重复**：`add_material` 等在“微信已处理但响应丢失”的极端场景下重试可能产生重复素材；草稿创建本身不重试，任务幂等键可防止重复任务。失败任务不会自动清理已上传的素材 / 图片。
- **无登录与多用户 / RBAC**：`APP_API_KEY` 只是一个共享密钥，不区分用户、不提供审计归属。对公网暴露前应置于 SSO / 反向代理认证与 TLS 之后，并设置强随机 key。
- **表结构由 Hibernate `ddl-auto=update` 管理**：没有 Flyway / Liquibase 迁移脚本；生产环境建议改用版本化迁移并评估索引 / 列类型。
- **进度为阶段映射**：不是外部 API 的字节级进度；轮询间隔 700ms。前端只对活动任务轮询，连续 3 次轮询失败后停止并展示错误。
- **产品边界**：只做“生成到草稿箱”。不包含文章编辑再保存、定时发布、模板管理、成本统计、自动群发、用户体系。
- **DEMO 内容不代表真实模型质量**：它是本地固定模板 + 本地 SVG，只用于验证任务编排、状态、存储、清洗与 UI 集成。
- **部署**：仓库不包含 Docker / Compose / Nginx 配置；按通用 Spring Boot + 静态前端部署即可。`frontend/dist` 是纯静态资源，生产环境需自行提供 `/api` 反向代理与 TLS。
- **其他**：未做多实例压测、容量规划或第三方安全审计；依赖版本需随安全更新维护。图片代理只接受 `mmbiz.qpic.cn`；Qwen 图片仅接受 `*.aliyuncs.com` 的 HTTPS 地址。启动恢复只在应用启动时执行一次，不做周期性扫描。

## 截图

| HTML 源码 | 刷新后保持历史与选中 |
|---|---|
| ![HTML 源码](docs/screenshots/demo-html-source.png) | ![刷新后](docs/screenshots/demo-after-reload.png) |

三张截图均由 `frontend/e2e/demo-workflow.spec.ts` 在真实离线演示流程中生成并覆盖：`docs/screenshots/demo-completed.png`、`demo-html-source.png`、`demo-after-reload.png`。
