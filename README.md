# GEO 智推矩阵

当前推进 S3 执行保障与 S4 工作台及交付。管理端已有客户与账号管理、素材和文本资源、知识库与提示词、AI 创作及算粒、AI 图片创作（文生图与图生图）、稿件审核、资源组稿和周期排期。发布计划支持暂停、恢复和停止，人工交付可下载素材包并登记回执。工作台支持按租户日期查看发布概况，发布记录支持导出客户交付 CSV。API 与 Worker 使用同一个 Spring Boot JAR，按 profile 分进程启动。素材库支持游标分页与批量重算派生，素材派生由 Worker 异步处理；模板制图可按版本化布局把标题/描述/品牌渲染成图直接入素材库；平台管理新增运行监控页，接出积压与延迟、状态分布、恢复演练与账务核验；文本资源支持按业务分类维护与归类，素材库支持多选打包下载，矩阵账号内联提示授权到期；智能制图按标题分类派生 GEO 短文并套模板批量出图；私信聚合与自动回复按渠道能力位开放（读取、回复分别声明）；智能体中心按分类维护系统提示词与常用资料；快速成片把多段视频直拼为一条成片（合成走可替换端口）；CI 覆盖后端单元与集成、前端类型检查与构建、第三方依赖许可扫描。开发和测试使用本机 MySQL 8.0.35 和 S3 兼容存储，全程不使用 Docker。 [开发设计文档](./doc/GEO智推矩阵开发设计文档.md) · [计划完成记录](./doc/GEO智推矩阵计划完成记录.md) · [变更记录](./doc/GEO智推矩阵变更记录.md)

## 本地启动

前端使用 Node.js 22.12+（或 20.19+ 的 20.x），可单独执行第 3 步。后端使用 JDK 17、Maven 3.6.3 或更高版本及本机 MySQL 8.0.35（InnoDB）。以下示例使用 PowerShell 7.1 或更高版本，从仓库根目录执行。

### 1. 连接现有 MySQL

默认连接本机 `127.0.0.1:3306` 的 `geo_matrix` 数据库。使用已获授权的项目账号，API 和 Worker 进程需继承相同的连接配置。数据库名或地址不同时设置 `GEO_DB_URL`。应用使用 UTC 会话时区，启动时不创建数据库或业务表。

首次初始化时，在本机 MySQL 连接中使用具有建库权限的账号执行：

```sql
CREATE DATABASE IF NOT EXISTS geo_matrix
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

```powershell
$env:GEO_DB_USER = Read-Host 'MySQL 项目用户名'
$env:GEO_DB_PASSWORD = Read-Host 'MySQL 项目密码' -MaskInput
```

#### 本地 S3 兼容存储（不使用 Docker）

开发环境用 s3proxy 提供 S3 API（数据落在本地目录），API 侧照常配置 `GEO_S3_*`：

```powershell
pwsh -File scripts/dev-s3.ps1 start     # http://127.0.0.1:19000，凭据 geo / geo-matrix-dev-secret
pwsh -File scripts/dev-s3.ps1 status
pwsh -File scripts/dev-s3.ps1 stop
```

启动 API 时带上对应变量；桶由 API 启动时幂等创建（`geo.storage.ensure-bucket` 可关）：

```powershell
$env:GEO_S3_ENDPOINT = 'http://127.0.0.1:19000'
$env:GEO_S3_ACCESS_KEY = 'geo'
$env:GEO_S3_SECRET_KEY = 'geo-matrix-dev-secret'
$env:GEO_S3_BUCKET = 'geo-media'
```

使用已有 S3 服务时，按下表设置地址、桶和凭据。未配置 S3 时，工作台会显示对象存储“待配置”，就绪接口返回 HTTP 503，可单独查看 `components.db.status` 核对数据库连接。

#### 开发用独立 MySQL 实例（不使用 Docker）

系统已有 3306 实例的凭据不在仓库内。开发与测试可以另起一份独立实例，与 3306 互不影响：

```powershell
pwsh -File scripts/dev-mysql.ps1 start     # 初始化并启动 127.0.0.1:3307，建 geo_matrix / geo_matrix_test 与账号
pwsh -File scripts/dev-mysql.ps1 status    # 查看端口、进程与库
pwsh -File scripts/dev-mysql.ps1 stop      # 正常关闭
```

脚本使用 `D:\java\mysql-8.0.35-winx64` 的二进制，数据目录固定在 `D:\Work\iTence\GEO-matrix-local\mysql`（**必须是纯 ASCII 路径**：mysqld 以 ANSI 参数解析 `--datadir`，含中文会被截断）。默认账号 `geo_matrix` / `geo_matrix_dev_2026`，仅限本机开发。使用该实例时设置：

```powershell
$env:GEO_DB_URL = 'jdbc:mysql://127.0.0.1:3307/geo_matrix'
$env:GEO_DB_USER = 'geo_matrix'
$env:GEO_DB_PASSWORD = 'geo_matrix_dev_2026'
```

### 2. 启动 API 与 Worker

启动时默认通过 Flyway 执行 V1 至 V21 的数据库迁移，项目账号需对 `geo_matrix` 具建表权限。数据库不可用时进程启动失败；仅做连通性诊断可设置 `GEO_DB_MIGRATE=false` 跳过迁移。

```powershell
mvn -f backend/pom.xml package
java -jar backend/target/geo-matrix-0.1.0-SNAPSHOT.jar --spring.profiles.active=api
```

在具有相同连接配置的另一终端启动 Worker。它以无 Web 端口的后台进程运行，Spring 定时任务调度仅在 `worker` profile 启用；AI 创作子任务与素材派生（缩略图、压缩版、视频封面帧）都由它认领，未启动时分别停在「待处理」和「生成中」。

```powershell
java -jar backend/target/geo-matrix-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker
```

API 默认监听 `127.0.0.1:8080`。存活探针检查 API 进程，就绪探针检查数据库连接和已配置桶的可访问性。依赖不可用时，就绪接口返回 HTTP 503 和各组件的状态。

```powershell
curl.exe -s http://127.0.0.1:8080/api/v1/health/liveness
curl.exe -s http://127.0.0.1:8080/api/v1/health/readiness
```

OpenAPI 文档在 `/v3/api-docs`，接口调试页在 [Swagger UI](http://127.0.0.1:8080/swagger-ui.html)。`/api/v1/**` 的 POST、PUT、PATCH 请求携带 `Idempotency-Key` 请求头时启用幂等：同键同请求返回原结果，同键不同内容返回 409。

### 调用流程（已连接 MySQL 后）

1. 初始化首个租户与管理员（仅可执行一次）：`POST /api/v1/auth/bootstrap`，请求体含 `tenantName`、`adminUsername`、`adminPassword`（至少 8 位）、`adminDisplayName`。
2. 登录：`POST /api/v1/auth/login`，响应含 Bearer 令牌（默认 12 小时）。后续请求携带 `Authorization: Bearer <token>`。
3. 管理员创建成员：`POST /api/v1/tenants/{tenantId}/members`（角色 ADMIN/OPERATOR/REVIEWER）。
4. 创建客户项目并分配成员：`POST /api/v1/projects`，成员 `role` 为 OPERATOR/REVIEWER。
5. 访问隔离：非成员与跨租户访问项目统一返回 404；管理动作身份不符返回 403；未登录返回 401。
6. 企业知识库：`GET|POST /api/v1/projects/{projectId}/knowledge-bases` 建库，`POST /api/v1/knowledge-bases/{id}/versions` 追加版本（未传字段保留原值），`GET /api/v1/knowledge-bases/{id}/versions` 查历史，`PATCH /api/v1/knowledge-bases/{id}` 设默认或归档；项目内默认库唯一。
7. 提示词模板：`GET /api/v1/prompt-templates?projectId=&type=` 同时返回系统模板与项目模板；`POST /api/v1/prompt-templates` 建项目模板，`POST /{id}/versions` 追加版本（系统模板 403），`POST /{id}/copy` 复制为项目模板。
8. AI 一键创作。`POST /api/v1/creation-requests/quote` 估算，`POST /api/v1/creation-requests` 提交后固定知识库和提示词版本并预占算粒。提交可按类型传 `promptVersions`（`templateId`、`version`），各缺省类型使用系统模板。`GET /api/v1/creation-requests/{id}` 查看进度和版本，`POST /api/v1/creation-jobs/{id}/retry` 补跑。Worker 需单独以 `worker` profile 启动。
9. 矩阵账号：`POST /api/v1/channel-accounts/manual` 登记发布目标（自动建当日额度桶），`GET /api/v1/channel-accounts?projectId=&channel=&groupId=` 列表，`PATCH /api/v1/channel-accounts/{id}` 改发布开关／上限，`POST /api/v1/channel-accounts/{id}/revoke` 撤销授权（同时清除令牌并关开关），`GET /api/v1/channel-accounts/{id}/quota` 看当日额度；分组用 `GET|POST /api/v1/account-groups` 与 `PUT /api/v1/account-groups/{id}/members`（带版本校验）。官方授权走 `POST /api/v1/channel-authorizations`（发起，返回授权地址与一次性 state）与 `POST /api/v1/channel-authorizations/{id}/complete`（提交授权码，须回带 state；换取令牌后 AES-GCM 加密落库并激活账号）。授权码由操作者在平台授权后回填，端点不是平台侧回调。
10. 稿件与审核。`POST /api/v1/content-drafts` 建稿，`POST /api/v1/content-drafts/{id}/revisions` 保存新版本，`POST /api/v1/content-drafts/{id}/submit` 提交审核，`POST /api/v1/content-revisions/{id}/review` 通过或退回。退回必填理由，限项目审核人员或租户管理员操作。审核辅助：`GET /api/v1/content-drafts/{id}/review-hints` 按企业知识库检查品牌用名、城市主题一致性、绝对化用语与证书案例来源，只提示不替代人工审核。
11. 预览与确认。支持人工交付、服务端到点、平台原生定时与终端执行四种执行方式；终端计划确认后进入待启动（READY），由在线终端启动后转进行中。视频计划的去重策略按计划内不复用、账号内不复用或允许复用，在预览中冻结稿件分配。`POST /api/v1/publish-plans/{id}/preview` 展开时点、账号与内容，并返回容量和冲突。`GET /api/v1/publish-plans/{id}/previews/{previewId}/candidates?offset=0&limit=50` 分页读取冻结候选。`POST /api/v1/publish-previews/{id}/confirm` 接收 `planRevision` 和 `acceptedSkippedCandidateIds`，跳过项使用预览中的 `index`。资源组稿由审核人员或租户管理员确认。账号日额度按租户时区的计划日统计。计划可在排期规则里设置 `minIntervalMinutes`（账号最小间隔，1～1440 分钟，留空不限制）：预览把同一账号相邻两条发布项间距不足的候选标为 `INTERVAL_TOO_SHORT`，既对照本计划内已排入的候选，也对照本项目其他计划的现存发布项（含首日零点之前、末日之后的相邻项）；间隔恰好等于该值视为满足。确认时在同一事务内复核，预览后被其他计划占到临近时点的返回 409 `PREVIEW_STALE`。确认支持 `Idempotency-Key` 重放。
12. 发布执行。Worker 先在短事务内发放发送许可，再在事务外经本地替身投递，结果归并后写尝试。平台原生定时（`PLATFORM_NATIVE`）在提交窗口内提前提交：Worker 认领窗口内的到期项，先按渠道规范校验内容、带解密令牌提交，并保存平台排期计划标识（`platformPlanId`），进入已提交；计划时点已过的项（Worker 停机或重试退避跨过窗口）改为立即提交，不会滞留。计划时点到达后才查询平台结果，同一项按 `GEO_PUBLISH_NATIVE_QUERY_INTERVAL_SECONDS` 退避，适配器返回"仍在排期"时保持已提交，回传实际发布时间则置已发布，超过 `GEO_PUBLISH_NATIVE_QUERY_TIMEOUT_HOURS` 仍无结果转待确认。`GET /api/v1/publish-records?projectId=&status=MANUAL_REQUIRED&contentType=` 筛选已到点的人工待办。`GET /api/v1/publish-items/{id}/materials` 下载排期版本的文案和有序原件 ZIP。`POST /api/v1/publish-items/{id}/receipt` 登记人工回执，已发布须填 `externalId` 或 `receiptUrl`，未发布须填 `note`。`POST /api/v1/publish-items/batch-receipt` 对多条人工项批量回执。`POST /api/v1/publish-items/batch-reconcile` 对多条待确认项逐条批量对账，`POST /api/v1/publish-items/batch-retry` 对多条失败或等待重试项批量重排队。`POST .../retry` 重试失败项时重新校验日额度，`POST .../skip` 跳过尚可取消的项。结果未知（`UNKNOWN`）的项由项目审核人员或租户管理员调用 `POST /api/v1/publish-items/{id}/reconcile` 对账，须填写核对理由，核为已发布时还须提供作品 ID 或凭证链接。回执与对账可填已核验的 `publishedAt`（ISO 8601，含时区）。`POST /api/v1/publish-items/{id}/evidence`（multipart，可带截图）登记发布回执或搜索凭证，`GET` 读取列表，`GET /api/v1/publish-evidence/{id}/download` 下载截图，`DELETE /api/v1/publish-evidence/{id}` 删除。
13. 素材派生：入库与重算都只排队，由 Worker 异步生成缩略图、压缩版或视频封面帧。`POST /api/v1/media-assets/{id}/variants` 提交重算（返回当前派生行，未完成的显示 `PENDING`），`GET .../variants` 看规格与状态，`GET .../download?kind=ORIGINAL|THUMBNAIL|COMPRESSED` 取签名地址，`GET .../thumbnail` 内联缩略图（视频封面未就绪时返回明确提示）。
14. 文本资源与算粒：`GET|POST /api/v1/text-resources`、`PATCH /api/v1/text-resources/{id}`、`GET|POST /api/v1/resource-groups`、`GET /api/v1/grain-wallet`、`GET /api/v1/grain-wallet/ledger`、`POST /api/v1/grain-wallet/grant`（演示充值，仅管理员）。
15. 素材入库：`POST /api/v1/media-assets/uploads`（项目、文件名、类型、大小）拿签名地址 → 直传 PUT → `POST /api/v1/media-assets/uploads/{id}/complete` 校验入库；未配桶 CORS 时用 `POST /api/v1/media-assets/{id}/content`（multipart）经 API 中转。列表 `GET /api/v1/media-assets?projectId=...` 支持游标分页：`limit` 取 1～200（默认 200），下一页把上一页最后一条的 `id` 作为 `beforeId` 传入；游标必须属于该项目，否则 400。归组/归档 `PATCH /api/v1/media-assets/{id}`，分组 `GET|POST /api/v1/media-groups`。批量重算派生 `POST /api/v1/media-assets/variants/regenerate`（`projectId` 与 1～100 个 `assetIds`）逐条隔离失败，返回排队、跳过与失败明细；同一素材同时只保留一个未完成任务。
16. 发布计划草稿：`POST /api/v1/publish-plans`（项目、任务名、用途、内容类型、执行方式、时区、排期、候选选择）→ `PATCH /api/v1/publish-plans/{id}`（必须带 `planRevision`，每次修改递增版本并写入不可变快照；版本过期返回 409 `PLAN_REVISION_STALE`）→ `GET /api/v1/publish-plans?projectId=...` 与 `GET /api/v1/publish-plans/{id}/versions`。草稿维护限租户管理员或该项目运营人员，审核人员只读。
17. 计划控制。项目审核人员或租户管理员可调用 `POST /api/v1/publish-plans/{id}/pause`、`/resume` 和 `/stop`。停止取消尚未开始的项，保留已到期的人工回执入口以及已提交或待确认的自动项；平台原生定时中平台已排期的项由恢复任务按适配器取消能力撤销，撤销失败或渠道不支持撤销时在发布项上留痕，平台仍会按原排期发布。
18. 工作台。 `GET /api/v1/workbench?projectId=&date=YYYY-MM-DD` 按租户时区汇总发布记录，省略日期时使用租户当天。发布成功按回执确认日期统计，其余状态按计划日期统计。模拟成功和待确认分别显示，试发有单独标记。点击工作台卡片进入相同日期和分类的明细；`GET /api/v1/publish-records` 新增可选的 `date`、`bucket`、`limit` 和 `beforeId`，后续页用上一页最后一条的发布项 ID 作为 `beforeId`。
19. 交付导出。项目审核与发布人员或租户管理员可调用 `POST /api/v1/delivery-exports`，提交 `projectId`、`from` 和 `to`（两端含当天）。CSV 包含状态计数、稿件、账号、回执确认时间、作品 ID、发布凭证链接、实际发布时间与搜索凭证数，最多 31 天或 1000 条。导出记录项目、操作者和日期口径。缺少经核验的发布时间时，CSV 对应列留空。搜索截图不计入发布成功数。
20. 通知汇总。`GET /api/v1/monitoring/notifications?projectId=&authWarningDays=7` 汇总需人工介入的发布项（待确认、待人工处理、异常）与账号授权提醒：已撤销、已失效的授权一律返回，生效中的授权只在到期日落入预警天数时返回；`GET /api/v1/monitoring/needs-attention?projectId=&limit=20` 只返回发布侧三类需介入项。通知为项目全量口径，不受工作台日期筛选影响。
21. 恢复演练。`GET /api/v1/monitoring?projectId=` 返回可执行队列积压与最老延迟、发布项状态分布、阻塞与待确认数量、渠道回调事件、创作任务失败率、账号与算粒状态及恢复累计。租户管理员可调用 `POST /api/v1/monitoring/recovery/drill`，对本租户执行租约恢复、等待重试重排队、渠道事件重放和尝试计数修复。`GET /api/v1/monitoring/recovery/verify` 核验本租户算粒总账、已确认作品数与尝试次数一致性。
22. 终端执行。管理端 `POST /api/v1/executors/pair-codes` 为项目和账号范围签发配对码（15 分钟内有效、一次使用），设备在终端用 `POST /api/v1/executors/pair` 换取设备凭据后，以 `X-Executor-Token` 请求头调用 `POST /api/v1/executors/heartbeat`（上报版本；在线与否按心跳时间与 `GEO_EXECUTOR_OFFLINE_SECONDS` 判定，版本过低时把原因写入设备的最近错误）、`POST /api/v1/executors/claim`（只返回已授权账号、计划已启动且到点的发布项，带尝试 ID）、`POST /api/v1/publish-attempts/{attemptId}/begin`（发放发送许可并返回稳定业务键）、`POST /api/v1/publish-attempts/{attemptId}/extend`（发布耗时长于租约时续租，只延长到期时间，不改状态、不增尝试）与 `POST /api/v1/publish-attempts/{attemptId}/report`（回传 DELIVERED／REJECTED／UNKNOWN／BLOCKED，按事件去重；租约失效后的回传返回 409，需人工对账）。计划侧用 `POST /api/v1/publish-plans/{id}/start` 携带 `deviceId` 启动，服务端复核设备在线、版本与计划账号授权范围；`GET /api/v1/executors?projectId=` 查看设备与授权范围，`PUT /api/v1/executors/{id}/grants` 调整范围，`POST /api/v1/executors/{id}/revoke` 撤销后立即停止新认领与新发送许可。

23. 模板制图：`GET|POST /api/v1/image-templates`（项目、名称、画布尺寸；布局含背景色与 1～6 个文本槽位）、`PATCH /api/v1/image-templates/{id}`（改布局追加版本、归档）、`GET .../{id}/versions` 看版本历史，`POST .../{id}/render` 渲染到素材库：`titles` 每个标题一张（最多 20），或 `count` 同文案 1～10 张，可指定输出分组。渲染用 Java2D 与 JDK 逻辑字体（不内嵌商用字体），产物来源标记 `TEMPLATE` 并自动排队派生。

24. 渠道回调。`POST /api/v1/webhooks/channels/{channel}` 校验 `X-Signature`（SHA-256(secret + 原始报文)），缺少 `GEO_CHANNEL_WEBHOOK_SECRET` 时拒绝回调。报文须带 `eventId`、`itemId`、发送许可的 `businessKey` 和 `result`（`SUCCEEDED`、`FAILED` 或 `UNKNOWN`），可附平台确认的 `publishedAt`。渠道事件按稳定事件标识去重，归并时检查发送尝试和发布项状态。

25. AI 图片创作。`POST /api/v1/image-generations` 提交文生图或图生图（`projectId`、`prompt`、`negativePrompt`、`spec` 如 `1080x1350`、`mode` 为 `TEXT2IMG` 或 `IMG2IMG`、`count` 1～10、`referenceAssetIds` 最多 3 个、可选 `groupId`）。图生图必须带同项目 `READY` 的图片素材，文生图不接受参考图；规格边长 200～2048。提交时按张预占算粒（`GEO_GRAIN_PRICE_IMAGE`），`ImageGenerationWorker` 在 worker profile 按缺失序号补齐，产物以来源 `AI` 入素材库并排队派生，未指定分组时自动建「AI 图片-xxxxxxxx」。`GET /api/v1/image-generations?projectId=&limit=` 与 `GET /api/v1/image-generations/{id}` 返回进度与成品引用；`POST /api/v1/image-generations/{id}/retry` 只补缺失张数并只为缺失部分重新预占。成功部分结算、其余退回，重复完成不重复扣费。

26. 文本资源分类与素材打包。`GET /api/v1/text-resources` 支持 `category` 过滤，`GET /api/v1/text-resources/categories?projectId=&kind=` 返回已有分类，`PATCH /api/v1/text-resources/{id}/category` 归类（传空串清除），`POST /api/v1/text-resources` 可带 `category`（≤64 字）；分类只影响维护视角，组稿与发布仍按分组取内容。素材打包：`POST /api/v1/media-assets/batch-download` 传 `projectId` 与 1～50 个 `assetIds`，先校验归属、状态（`READY`／`ARCHIVED`）与总量（≤300MB），ZIP 完整写到临时文件后再回写（中途存储失败返回错误，不会产出半截包）。

27. 智能制图。`POST /api/v1/smart-image-tasks` 传 `projectId`、`titleCategory`（标题资源分类）、`templateId`（须 ACTIVE）、可选 `knowledgeBaseId`（留空用项目默认库）、`articleLength`（100～600）、`count`（1～10）与可选 `groupId`。提交时按分类取 ACTIVE 标题并冻结，`SmartImageWorker` 在 worker profile 先补 GEO 短文（入 `text_resource`，`kind=DESCRIPTION`、`category=标题分类`），再经模板渲染出图（`media_asset` 来源 `TEMPLATE`，`creation_job_id` 为任务号、`output_no` 为序号）。算粒只按短文计（`GEO_GRAIN_PRICE_DESCRIPTION`），模板渲染是本机合并不计费；`GET /api/v1/smart-image-tasks?projectId=` 与 `/{id}` 返回进度、短文与成品，`POST /{id}/retry` 只为缺失序号补跑。

28. 私信聚合与自动回复。适配器按能力位开放：`GET /api/v1/channel-messages/capabilities?projectId=` 返回每个账号的 `readEnabled`／`replyEnabled`、未读数与同步状态；`POST /channel-messages/sync`（`projectId`、`accountId`）按渠道游标拉取，消息以（账号，平台消息号）唯一去重；`GET /channel-messages?projectId=&accountId=&unreadOnly=&limit=`、`POST /channel-messages/{id}/read`、`POST /channel-messages/{id}/replies`（内容 1～1000 字，回复成功后写一条 `OUT` 消息）。渠道未声明能力时返回 409 `CHANNEL_CAPABILITY_UNAVAILABLE`。自动回复：`GET|POST /auto-reply-rules`、`PATCH|DELETE /auto-reply-rules/{id}`（`KEYWORD` 或 `DEFAULT`、关键词 ≤20 个、`priority` 0～1000、`accountId` 留空表示项目级）、`GET /auto-reply-logs?projectId=`；`AutoReplyWorker` 在 worker profile 每轮处理 20 条未回复消息，按账号专属 → 项目级、同层优先级升序匹配，一条消息只回一次。多租户部署可设置 `GEO_DELIVERY_AUTO_REPLY_TENANT_ID` 让 Worker 只扫描指定租户（留空为全部租户）。

29. 智能体中心。`POST /api/v1/agents`（`projectId`、`name`、`category`、`description`、`systemPrompt` 1～2000 字、`knowledgeBaseIds` ≤5）建目录，同名 409；`GET /api/v1/agents?projectId=&category=&keyword=&status=` 默认只返回 `ACTIVE`，`GET /agents/categories` 返回已有分类；`PATCH /agents/{id}` 改内容或传 `archive` 归档与恢复。关联知识库须为同项目 `ACTIVE` 库。本轮只做目录与系统提示词，聊天能力等模型权限确认后再开。

30. 快速成片。`POST /api/v1/video-mix-tasks`（`projectId`、`title`、`script`、`subtitleEnabled`、`durationSeconds` 3～60、`spec` 如 `1080x1920`、`clipAssetIds` 1～10 段同项目 `READY` 视频、可选 `groupId`）提交后按次预占算粒（`GEO_GRAIN_PRICE_MIX`，默认 20），`VideoMixWorker` 在 worker profile 下载素材、经 `VideoComposer` 合成、上传产物并以来源 `MIX` 入素材库（自动排队派生封面帧），成功结算、失败退回。`GET /api/v1/video-mix-tasks?projectId=` 与 `/{id}` 返回进度与产物，`POST /{id}/retry` 重排失败任务。合成实现由 `geo.video.provider` 选择：默认 `stub` 用 jcodec 本地编码（取每段首帧、cover 缩放、5fps、标题与字幕烧入），接 FFmpeg 或外部服务时实现同一端口即可。

### 3. 独立启动管理端

```powershell
cd frontend
npm ci
npm run dev
```

打开[本地工作台](http://127.0.0.1:5173/workbench)。默认由浏览器从前端端口 `5173` 直接请求 `http://127.0.0.1:8080/api/v1`。开发配置在 [frontend/.env.development](./frontend/.env.development)。本机覆盖值可写入同目录的 `.env.development.local`，修改后重启 Vite。

### 分开部署前端和 API

1. 在前端目录的 `.env.production.local` 或构建环境中设置 `VITE_API_BASE_URL`，值为浏览器可访问的 API 完整地址，包含 `/api/v1`。生产默认值为 `/api/v1`，适用于由站点反向代理转发 API 的部署。[生产配置](./frontend/.env.production)
2. 在前端目录执行 `npm ci` 和 `npm run build`，将生成的 `dist/` 部署到静态站点，并将前端路由回退到 `index.html`。API 地址在构建时写入产物，修改后需重新构建。
3. 独立域名或端口部署时，在 API 进程设置 `GEO_CORS_ALLOWED_ORIGINS` 为前端站点的来源（协议、主机及非默认端口），多个来源用逗号分隔，修改后重启 API。前端使用浏览器可访问的 API 地址，后端监听地址由 `GEO_API_BIND` 控制。

## 目录与模块

| 位置 | 职责 |
| --- | --- |
| `frontend/src/` | Vue 3、TypeScript、Element Plus 管理端，含路由、工作台和健康接口调用 |
| `backend/src/main/java/cn/itence/geo/` | `project` 租户、成员、客户项目与访问权限，`publishing` 发布计划、预览确认、执行器与终端配对/认领/回传，`creation` 创作、图片生成与费用，`media` 媒体与派生队列，`graphics` 模板制图，`content` 稿件，`channel` 渠道，`monitoring` 运行可见性 |
| `frontend/src/views/` | 工作台、登录与初始化、客户项目、成员管理、发布计划（含预览/确认/终端启动）、发布记录（尝试/回执/重试）、执行终端（配对码、设备、授权范围）、素材库（含预览/下载/批量下载打包/派生/翻页/批量重算）、模板制图（模板编辑与渲染）、智能制图（分类标题 → GEO 短文 → 模板出图）、企业知识库、提示词管理、智能体中心（分类目录与系统提示词）、AI 一键创作、AI 图片创作（文生图/图生图/补跑）、创作历史、算粒明细、文本资源（分类维护与归类）、矩阵账号（授权到期提醒）、稿件与审核、私信聚合（能力卡片、同步、展开回复）、自动回复（规则与回复日志）、快速成片（多镜头直拼、字幕、封面预览）、运行监控（积压与延迟、发布项状态分布、账号与算粒、恢复演练、账务核验）、模块规划占位页 |
| `frontend/src/layout/` | 若依式后台布局（侧栏、导航、标签页、内容区）；`menu.ts` 按复刻方案复原原站目录，未实现模块指向规划占位页 |
| `scripts/dev-mysql.ps1` | 本地开发用 MySQL 8.0.35 独立实例（启动、停止、状态），不使用 Docker |
| `scripts/dev-s3.ps1` | 本地开发用 S3 兼容存储 s3proxy（启动、停止、状态），不使用 Docker |
| `scripts/license-scan.mjs` | 第三方依赖许可扫描（后端读 Maven 许可清单、前端读锁文件），CI 与本地共用 |
| `.github/workflows/ci.yml` | CI：后端单元与集成、前端类型检查与构建、许可扫描三个作业；不声明容器 |
| `backend/src/main/java/cn/itence/geo/common/` | 统一错误码、登录身份（`auth`）、`Idempotency-Key` 幂等处理、审计日志等横切基础设施 |
| `backend/src/main/resources/` | API 与 Worker 的共享配置、Worker 进程配置、数据库迁移脚本 |
| `compose.yaml` | 可选的本地 SeaweedFS。需要本地媒体桶时，设置 S3 凭据后执行 `docker compose --profile local-storage up -d storage` |

## 测试

```powershell
mvn -f backend/pom.xml test
```

单元测试直接运行。集成测试（幂等与审计 9、计划草稿与权限 8、媒体入库 4、媒体派生 4、素材列表分页与批量重算 3、素材处理队列 3、模板制图 2、视频规格 1、知识库与提示词 5、创作链路 3、图片生成 5、文本分类 2、素材批量下载 3、智能制图 4、私信与自动回复 4、智能体目录 3、快速成片 3、渠道账号 4、渠道授权 6、稿件与审核 4、审核辅助 2、预览与确认 12、发布执行 4、执行保障与交付 6、平台原生定时与去重 3、批量与通知 3、监控与恢复 3、终端执行 8）需要真实 MySQL 8.0.35 与 S3 兼容存储（本项目不使用 Docker）：预先创建测试库并起好 S3 后设置 `GEO_TEST_DB_*` 与 `GEO_S3_*`，任一未配置时自动跳过（幂等测试键带运行前缀；计划与媒体测试在每个用例前清空组织类数据）。

```powershell
$env:GEO_TEST_DB_URL = 'jdbc:mysql://127.0.0.1:3307/geo_matrix_test'
$env:GEO_TEST_DB_USER = 'geo_matrix'
$env:GEO_TEST_DB_PASSWORD = 'geo_matrix_dev_2026'
mvn -f backend/pom.xml test
```

当前共 220 项：单元 96 项直接执行；其余 124 项集成测试需 `GEO_TEST_DB_*` 指向的 MySQL（其中 19 项还需 `GEO_S3_*`）。未配置数据库时报告 `Tests run: 220, Skipped: 124`（执行的 96 项全过）；只配 MySQL 时实测 `Tests run: 220, Failures: 0, Errors: 0, Skipped: 19`（CI 即此口径，跳过项依赖对象存储）；补齐 S3 后为本机全绿 `Tests run: 220, Failures: 0, Errors: 0, Skipped: 0`。

## 持续集成与分支策略

[![CI](https://github.com/lovemwei/geo_matrix/actions/workflows/ci.yml/badge.svg)](https://github.com/lovemwei/geo_matrix/actions/workflows/ci.yml)

- 流水线 [.github/workflows/ci.yml](./.github/workflows/ci.yml) 三个作业：后端（`mvn -B -f backend/pom.xml test`，用托管镜像自带的 MySQL 8.0 建 `geo_matrix_test`）、前端（`npm ci` + `npm run build`）、第三方依赖许可扫描（[`scripts/license-scan.mjs`](./scripts/license-scan.mjs)）。
- 不声明容器：本项目不使用 Docker，CI 也不使用 `services:`；依赖对象存储的 19 项集成用例在 CI 自动跳过，因此发布前仍以本机全绿基线为准。
- 分支模型、`main` 保护规则、提交与发布标签、许可判定口径与处置决定、常见失败排查见[分支策略与持续集成](./doc/分支策略与持续集成.md)。

```powershell
# 与 CI 等价的三步（本机；先起 3307 与 19000 并设置 GEO_TEST_DB_* / GEO_S3_*）
mvn -o -f backend/pom.xml test
cd frontend; npm ci; npm run build; cd ..
mvn -B -f backend/pom.xml org.codehaus.mojo:license-maven-plugin:2.4.0:add-third-party -Dlicense.excludedScopes=test
node scripts/license-scan.mjs backend
node scripts/license-scan.mjs frontend
```

## 连接配置

| 环境变量 | 默认值或用途 |
| --- | --- |
| `GEO_DB_URL` | `jdbc:mysql://127.0.0.1:3306/geo_matrix` |
| `GEO_DB_USER`、`GEO_DB_PASSWORD` | 默认数据库用户为 `geo_matrix`，密码由运行环境提供 |
| `GEO_DB_MIGRATE` | 默认 `true`，启动时执行 Flyway 迁移；设为 `false` 跳过迁移（用于数据库不可用时的连通性诊断） |
| `GEO_S3_ENDPOINT`、`GEO_S3_BUCKET` | `http://127.0.0.1:19000`、`geo-media` |
| `GEO_STORAGE_UPLOAD_TTL_MINUTES`、`GEO_STORAGE_ENSURE_BUCKET` | 预签名有效期（默认 15 分钟）、启动时幂等建桶（默认 `true`） |
| `GEO_MEDIA_MAX_IMAGE_BYTES`、`GEO_MEDIA_MAX_VIDEO_BYTES` | 图片 15MB、视频 200MB 入库上限 |
| `GEO_MEDIA_MAX_VIDEO_DURATION_SECONDS` | 视频时长上限（能解析出时长时校验），默认 300 秒 |
| `GEO_MEDIA_PROCESSING_POLL_INTERVAL_MS`、`GEO_MEDIA_PROCESSING_INITIAL_DELAY_MS` | 素材派生队列的 Worker 轮询与首次延迟，默认 2000 / 3000 毫秒 |
| `GEO_MEDIA_PROCESSING_BATCH_SIZE` | 单轮认领上限，默认 5 |
| `GEO_MEDIA_PROCESSING_LEASE_SECONDS` | 处理租约，超时未完成则由下一轮收回重排，默认 120 秒 |
| `GEO_MEDIA_PROCESSING_MAX_ATTEMPTS`、`GEO_MEDIA_PROCESSING_RETRY_BACKOFF_SECONDS` | 失败重试上限与线性退避基数，默认 3 次 / 60 秒 |
| `GEO_TEXT_MODEL_PROVIDER`、`GEO_IMAGE_MODEL_PROVIDER` | 文本／图片模型实现，默认 `stub`（本地确定性替身） |
| `GEO_GRAIN_PRICE_TITLE/TOPIC/DESCRIPTION/IMAGE` | 每单位算粒单价，默认 1/1/2/10 |
| `GEO_CREATION_POLL_INTERVAL_MS` | Worker 轮询间隔，默认 2000 毫秒 |
| `GEO_PUBLISH_LEASE_TTL_SECONDS` | 发布租约与发送许可有效期，默认 120 秒 |
| `GEO_PUBLISH_MAX_ATTEMPTS` | 单发布项最大尝试次数，达到后明确失败，默认 3 |
| `GEO_PUBLISH_RETRY_BACKOFF_SECONDS` | 失败后等待重试的退避秒数，默认 300 |
| `GEO_PUBLISH_RECOVER_INTERVAL_MS` | 发布恢复扫描间隔，默认 15000 毫秒 |
| `GEO_PUBLISH_NATIVE_WINDOW_MINUTES` | 平台原生定时的提前提交窗口（分钟），默认 1440 |
| `GEO_PUBLISH_NATIVE_QUERY_INTERVAL_SECONDS` | 原生定时结果查询的退避间隔（秒），默认 180 |
| `GEO_PUBLISH_NATIVE_QUERY_TIMEOUT_HOURS` | 原生定时结果查询超时（小时），超过计划时点该时长仍未回传则转人工对账，默认 24 |
| `GEO_EXECUTOR_MIN_VERSION` | 终端最低版本，低于该版本的设备不允许启动计划与认领，默认 1.0.0 |
| `GEO_EXECUTOR_PAIR_CODE_TTL_MINUTES` | 配对码有效期（分钟），默认 15 |
| `GEO_EXECUTOR_OFFLINE_SECONDS` | 心跳超过该秒数判为离线，默认 90 |
| `GEO_EXECUTOR_CLAIM_LIMIT` | 单次认领上限，默认 5（请求可覆盖，服务端夹在 1～20） |
| `GEO_EXECUTOR_LEASE_SECONDS` | 终端认领与发送许可的租约时长，默认 300；发布耗时更长时由终端调用 `extend` 续租 |
| `GEO_CHANNEL_WEBHOOK_SECRET` | 渠道回调验签密钥，用于校验 `X-Signature`，未配置时拒绝回调 |
| `GEO_DELIVERY_AUTO_REPLY_TENANT_ID` | 自动回复 Worker 的租户分片；留空扫描全部租户，设置后只处理该租户的消息 |
| `GEO_CHANNEL_PROVIDER` | 渠道适配实现：`stub`（默认本地替身，通配所有渠道并打印替身告警）/ `douyin`（抖音适配骨架，未覆盖的渠道直接失败） |
| `GEO_CHANNEL_REDIRECT_URI` | 官方授权回调地址，写入授权会话并传给平台；留空表示由平台控制台配置 |
| `GEO_PUBLISH_PROVIDER` | 发布通道：`stub`（默认）/ `channel`（走渠道适配实现，需同时配置 `GEO_CHANNEL_PROVIDER`） |
| `GEO_CHANNEL_TOKEN_SECRET` | 渠道令牌加密密钥，经 SHA-256 派生 AES-256-GCM 密钥；生产必须配置，未配置时拒绝加密并返回配置错误 |
| `GEO_DOUYIN_APP_KEY`、`GEO_DOUYIN_APP_SECRET` | 抖音开放接口凭据；`GEO_CHANNEL_PROVIDER=douyin` 时必填，未配置返回明确错误 |
| `GEO_S3_ACCESS_KEY`、`GEO_S3_SECRET_KEY` | 本地 S3 服务的凭据。连接已有 S3 服务时使用有目标桶权限的专用凭据 |
| `GEO_API_BIND`、`GEO_API_PORT` | API 默认监听地址为 `127.0.0.1`，端口为 `8080` |
| `VITE_API_BASE_URL` | 前端 API 地址，支持含 `/api/v1` 的完整地址或同域路径。所有 `VITE_` 变量对浏览器公开 |
| `GEO_API_ORIGIN` | 前端开发环境的 API 来源，默认使用本机的 `GEO_API_PORT`（默认 `8080`）。将 `VITE_API_BASE_URL` 设为 `/api/v1` 时，Vite 开发代理使用此上游 |
| `GEO_CORS_ALLOWED_ORIGINS` | API 接受的浏览器来源，默认 `http://127.0.0.1:5173,http://localhost:5173` |

