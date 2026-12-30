# GEO 智推矩阵变更记录

## 2026-12-30 · 修复审查遗留的 P2/P3 项

按[未提交改动代码审查](./未提交改动代码审查.md)第 3 节清单修复四项不依赖平台凭据的问题，并补 2 个集成用例；其余平台/架构类项保留排期。

### 批量下载先落临时文件（P2）

- `MediaService.buildBatchFile` 先把 ZIP 完整写到临时文件，`MediaController` 在响应提交前写完再回写 `Content-Length` 并删除临时文件；存储读取失败（如入库大小与对象不一致）会在响应提交前抛出 `MEDIA_STORAGE_UNAVAILABLE`（503），不再返回 200 加半截损坏 ZIP。
- 新增 `MediaBatchDownloadIntegrationTest.returnsErrorInsteadOfBrokenZipWhenStorageReadFailsMidway`：篡改第二张素材的 `size_bytes` 模拟中途失败，断言 503 且响应不是 ZIP。

### 自动回复 Worker 可租户分片（P2）

- `DeliveryRepository.pendingAutoReply(limit, tenantId)` 支持按租户过滤；`AutoReplyProcessor` 读取 `geo.delivery.auto-reply.tenant-id`（`GEO_DELIVERY_AUTO_REPLY_TENANT_ID`，默认空 = 全部租户）。单租户默认行为不变，多租户可为每个租户各起一个 Worker 并设置该变量。
- 新增 `DeliveryIntegrationTest.pendingAutoReplyCanBeScopedToTenant`：无过滤、按当前租户、按不存在的租户三种口径核对。

### 算粒流水按业务来源标记（P3）

- `GrainService.reserve/settle/release` 新增带 `refType` 的重载（旧签名保留，默认 `creation_request` / `creation_job` 兼容既有调用）；图片创作、智能制图、快速成片的预占、结算与退回分别写入 `image_generation`、`smart_image_task`、`video_mix_task`，不再全部记成 `creation_job`。
- `ImageGenerationIntegrationTest` 增补流水 `refType` 断言。

### 授权到期天数随停留刷新（P3）

- 矩阵账号页新增 `now` 响应式时间（每 60 秒刷新，卸载时清理定时器），授权到期提醒、剩余天数标签与等级在页面跨天后自动更新，不再停在打开时的计算值。

### 验证

- 后端全量 220 项通过（真实 MySQL 8.0.35 + S3 兼容存储，0 失败 0 跳过）；前端 `npm run build`（vue-tsc + vite）通过。

## 2026-12-10 · B5-2：快速成片（V27，占位清零）

补齐最后一个占位「快速成片」。按约定落**最小集**：标题 + 多镜头直拼 + 可选字幕；合成走可替换端口，本地替身用 jcodec 编出真实 MP4，接 FFmpeg 或外部合成服务时只换 `VideoComposer` 实现。至此侧栏 28 个入口全部有真实页面。

### 数据与计费（V27）

- `video_mix_task`：单表兼队列（`attempts`、`available_at`、`lease_until`、`last_error`）；冻结标题、脚本、字幕开关、时长、规格与素材列表；产物以（任务号，序号 1）唯一，补跑不重复入库。
- 算粒新增 `MIX` 单价（`GEO_GRAIN_PRICE_MIX`，默认 20），快速成片**按次**计费：提交预占、成功结算、失败整笔退回；`GrainProperties.priceOf` 增加 `MIX` 分支。

### 合成端口

- 新增 [VideoComposer](../backend/src/main/java/cn/itence/geo/mix/VideoComposer.java) 端口（`Clip`／`ComposeRequest`／`Composed`）与 [StubVideoComposer](../backend/src/main/java/cn/itence/geo/mix/StubVideoComposer.java)：
  - 逐段取首帧（`FrameGrab`）按 cover 缩放，坏素材回退品牌渐变，不拖垮整批；
  - 用 `AWTSequenceEncoder`（jcodec-javase）按 5fps 编成 H.264 MP4，无音轨；标题在前 2 秒烧入顶部，字幕烧入底部；
  - 规格边长 200～2048 且取偶数，满足编码器要求；
  - 目标时长按段数均分帧数。真实实现换 FFmpeg 或外部服务，接口不变。
- 配置 `geo.video.provider`（默认 `stub`）、`GEO_VIDEO_POLL_INTERVAL_MS`、`GEO_VIDEO_LEASE_SECONDS`。

### 接口与执行

- `mix` 包 6 个类：[VideoMixTaskService](../backend/src/main/java/cn/itence/geo/mix/VideoMixTaskService.java)（校验、预占、补跑）、`VideoMixTaskController`、`VideoMixTaskProcessor`（下载素材 → 合成 → 上传）、`VideoMixPersistence`（入库、派生排队、结算）、`VideoMixWorker`（仅 worker profile，单轮 1 条）、`VideoMixTaskRepository`。
- 接口：`POST /api/v1/video-mix-tasks`（`projectId`、`title`、`script`、`subtitleEnabled`、`durationSeconds` 3～60、`spec`、`clipAssetIds` 1～10、可选 `groupId`）、`GET /video-mix-tasks?projectId=&limit=`、`GET /{id}`、`POST /{id}/retry`。
- 素材必须是同项目 `READY` 视频，图片素材 400、跨项目 404；产物来源 `MIX` 入素材库并自动排队派生封面帧。

### 管理端

- 新增 [VideoMixView](../frontend/src/views/VideoMixView.vue) 与 [api/videoMix.ts](../frontend/src/api/videoMix.ts)：标题、脚本、时长、规格、字幕开关、素材多选（显示每段时长）、输出分组；结果区显示状态、预占与结算、封面帧（派生就绪后出现）、播放/下载、失败补跑；最近 20 条记录，进行中每 4 秒刷新。
- 菜单「私信与视频混剪 › 快速成片」从 `/roadmap/video-mix` 换成 `/video-mix`，占位路由随 `roadmapEntries` 清空。

### 验证

- 新增 [VideoMixIntegrationTest](../backend/src/test/java/cn/itence/geo/mix/VideoMixIntegrationTest.java) 3 项：两段素材合成（产物 `video/mp4` 320×320、按次结算 20、钱包 80/0）、图片素材与跨项目素材拒绝、时长越界拒绝。测试素材与产物都是真实 MP4（测试内用 jcodec 生成，不塞二进制夹具）。
- 后端全量 217 项通过；前端 `vue-tsc` 与 `vite build` 通过；服务已重启，`geo_matrix` 迁移到 V27。

## 2026-12-10 · B5-1：智能体中心（V26）

补齐「提示词与智能体」下的智能体中心。按复刻方案的实测范围，本轮只做**目录与系统提示词**：分类、名称、描述、提示词与常用资料。聊天能力依赖可用模型与平台权限，等确认后再接，不先放一个连不上模型的对话框。

### 数据（V26）

- `agent_definition`：项目内名称唯一；`category` 用于分组与筛选；`system_prompt` 最多 2000 字；`knowledge_base_ids` 存逗号分隔的知识库 ID（最多 5 个）；`status` 取 `ACTIVE`／`ARCHIVED`。
- 归档不删除记录，`GET /agents` 默认只返回 `ACTIVE`，带 `status=ARCHIVED` 才看归档项。

### 接口

- `POST /api/v1/agents`（`projectId`、`name`、`category`、`description`、`systemPrompt`、`knowledgeBaseIds`）→ 201；同名 409。
- `GET /api/v1/agents?projectId=&category=&keyword=&status=`：按分类精确、名称模糊、状态过滤；`GET /agents/categories` 返回已有分类（筛选与输入建议）。
- `GET /agents/{id}`、`PATCH /agents/{id}`（改名称／分类／描述／提示词／关联库，或 `archive` 归档与恢复）。
- 关联知识库必须是同项目的 `ACTIVE` 库，跨项目返回 404；列表类接口走 `requireViewable`，改写类走 `requirePlanEditor`。

### 管理端

- 新增 [AgentsView](../frontend/src/views/AgentsView.vue) 与 [api/agents.ts](../frontend/src/api/agents.ts)：按分类分组的卡片网格（名称、描述、提示词三行预览、常用资料标签）、名称搜索（300ms 防抖）、"含已归档"开关、新建与编辑对话框（分类可 `allow-create` 直接输入新分类）、归档与恢复。
- 菜单「提示词与智能体 › 智能体中心」从 `/roadmap/agents` 换成 `/agents`。

### 验证

- 新增 [AgentIntegrationTest](../backend/src/test/java/cn/itence/geo/agent/AgentIntegrationTest.java) 3 项：建目录与分类／关键词检索和归档、同名 409 与跨项目知识库 404、空白提示词 400。
- 后端全量 214 项通过；前端 `vue-tsc` 与 `vite build` 通过；服务已重启，`geo_matrix` 迁移到 V26。

## 2026-12-10 · B4：私信聚合与自动回复（V25）

按[导航功能缺口盘点](./导航功能缺口盘点.md)的 B4 批次补齐「私信与视频混剪」下的两个入口。读取与回复被拆成两项独立能力：适配器只有显式声明能力位，接口才开放，界面据此隐藏入口——与原站「网页端暂不支持回复」的口径一致，不把不可用的操作画成可点。

### 渠道能力位

- [ChannelAdapter](../backend/src/main/java/cn/itence/geo/channel/ChannelAdapter.java) 新增 `Capability`（`MESSAGE_READ`／`MESSAGE_REPLY`）、`supports(Capability)` 与私信端口 `fetchMessages`／`reply`；默认实现直接抛 `CHANNEL_CAPABILITY_UNAVAILABLE`，真实适配必须显式声明。
- `StubChannelAdapter` 同时开放两项能力：同步返回一条固定消息（验证重复拉取去重）与一条随机消息；回复返回稳定的 `stub-out-*` 消息号。`DouyinChannelAdapter` 不声明能力，走默认拒绝，避免把未验证的平台能力画成可用。
- `ErrorCode` 新增 `CHANNEL_CAPABILITY_UNAVAILABLE`（409）。

### 数据（V25）

- `channel_message`：私信正文与状态，`(account_id, external_message_id)` 唯一，重复同步直接跳过；`read_at`／`replied_at` 分别记录已读与回复。
- `channel_message_sync`：每账号一条游标与最近错误。
- `auto_reply_rule`：`KEYWORD`／`DEFAULT`，`account_id` 为空表示项目级，`priority` 决定同层匹配顺序。
- `auto_reply_log`：`message_id` 唯一，保证一条消息只自动回一次。
- 踩坑记录：`cursor` 是 MySQL 保留字，同步游标列改名 `sync_cursor`；测试库需清理失败迁移记录后重跑。

### 接口与服务

- `delivery` 包新增 [DeliveryService](../backend/src/main/java/cn/itence/geo/delivery/DeliveryService.java)（同步、列表、已读、人工回复、规则 CRUD、能力查询）、[DeliveryController](../backend/src/main/java/cn/itence/geo/delivery/DeliveryController.java)、[AutoReplyProcessor](../backend/src/main/java/cn/itence/geo/delivery/AutoReplyProcessor.java)（规则匹配与发送）、[AutoReplyWorker](../backend/src/main/java/cn/itence/geo/delivery/AutoReplyWorker.java)（仅 worker profile）与 `DeliveryRepository`。
- 接口：`GET /channel-messages/capabilities`、`GET /channel-messages`、`POST /channel-messages/sync`、`POST /channel-messages/{id}/read`、`POST /channel-messages/{id}/replies`；`GET|POST /auto-reply-rules`、`PATCH|DELETE /auto-reply-rules/{id}`、`GET /auto-reply-logs`。
- 匹配顺序：账号专属规则优先于项目级，同层按 `priority` 升序；关键词命中优先于默认回复。人工先回复过的消息不会再被自动回复（共用 `replied_at`）。

### 管理端

- 新增 [MessagesView](../frontend/src/views/MessagesView.vue)：账号能力卡片（读取／回复是否开放、未读数、最近同步与错误）、账号与未读筛选、同步按钮（仅能力开放时出现）、消息表（展开看全文、标记已读、直接回复）。
- 新增 [AutoReplyView](../frontend/src/views/AutoReplyView.vue)：规则表（匹配方式、关键词、文案、账号范围、优先级、启用开关）、新建与编辑对话框、最近回复记录（已回复／失败／跳过与原因）。
- 菜单「私信与视频混剪 › 私信聚合」与「自动回复」从 `/roadmap/*` 换成 `/messages` 与 `/auto-reply`。

### 验证

- 新增 [DeliveryIntegrationTest](../backend/src/test/java/cn/itence/geo/delivery/DeliveryIntegrationTest.java) 3 项：能力位与同步去重（两次同步 fetched 2／stored 2 与 1）、已读与人工回复（生成 OUT 消息）、自动回复关键词命中且只回一次、跨项目账号 404 与关键词规则校验。
- 后端全量 211 项通过（真实 MySQL 8.0.35 + S3）；前端 `vue-tsc` 与 `vite build` 通过；服务已重启，`geo_matrix` 迁移到 V25。

## 2026-12-10 · B3：智能制图（V24）

按[导航功能缺口盘点](./导航功能缺口盘点.md)的 B3 批次补齐「智能制图」：按标题分类取标题、用知识库补 GEO 短文、再套版本化模板批量出图。B2 的分类维度正是这块的前置，至此「GEO/SEO 优化 → 智能制图 → 素材库」连成闭环。

### 数据与队列（V24）

- 新增 V24 `smart_image_task`：单表既做业务记录又做队列（`attempts`、`available_at`、`lease_until`、`last_error`）；`titles_json` 冻结提交时的标题列表，`template_id` 与 `article_length` 一并冻结，避免排期中改标题或改模板影响已提交批次。
- `graphics` 包新增 [SmartImageTaskService](../backend/src/main/java/cn/itence/geo/graphics/SmartImageTaskService.java)（校验、预占、补跑）、[SmartImageTaskController](../backend/src/main/java/cn/itence/geo/graphics/SmartImageTaskController.java)、[SmartImageTaskProcessor](../backend/src/main/java/cn/itence/geo/graphics/SmartImageTaskProcessor.java)（短文 + 渲染）、[SmartImagePersistence](../backend/src/main/java/cn/itence/geo/graphics/SmartImagePersistence.java)（短文入库、结算与状态）、[SmartImageWorker](../backend/src/main/java/cn/itence/geo/graphics/SmartImageWorker.java)（仅 worker profile）与 `SmartImageTaskRepository`。
- 接口：`POST /api/v1/smart-image-tasks`（`projectId`、`titleCategory`、`templateId`、可选 `knowledgeBaseId`、`articleLength` 100～600、`count` 1～10、可选 `groupId`）、`GET /smart-image-tasks?projectId=&limit=`、`GET /smart-image-tasks/{id}`、`POST /smart-image-tasks/{id}/retry`。
- 提交校验：模板须 ACTIVE 且属于该项目；知识库留空用项目默认库；分类下没有 ACTIVE 标题时返回 400 并提示先归类。

### 执行与账务

- 短文按冻结标题逐条生成，`TextModel` 收到「围绕标题「…」撰写 GEO 短文」提示（替身忽略提示但按序号稳定）；短文入 `text_resource`（`kind=DESCRIPTION`、`category=标题分类`、来源 `AI`），任务号 + 序号唯一，补跑不重复生成。
- 渲染走 [ImageTemplateService](../backend/src/main/java/cn/itence/geo/graphics/ImageTemplateService.java) 新增的 `renderForTask`：Worker 没有登录身份，按任务冻结的租户、项目与模板渲染；产物写 `media_asset`（来源 `TEMPLATE`、`creation_job_id` = 任务号、`output_no` = 序号）并排队派生。公开的 `render` 接口改为复用同一 `store` 实现，两条路径入库口径一致。
- 算粒只按短文计（DESCRIPTION 单价），模板渲染是本机合并不计费；每次尝试按新增短文数结算、其余退回，业务键带尝试序号，重复完成不重复扣费。
- 状态：出图数与标题数一致为 `SUCCEEDED`，部分为 `PARTIAL`，全失败为 `FAILED`；补跑只为缺失序号重新预占。

### 管理端

- 新增 [SmartImageView](../frontend/src/views/SmartImageView.vue) 与 [api/smartImage.ts](../frontend/src/api/smartImage.ts)：表单选标题分类、模板、知识库、短文长度、张数与输出分组；结果区显示进度、预占与结算、成品网格与本批 GEO 短文；最近 20 条记录可补跑，进行中每 4 秒刷新。
- 菜单「AI 图片与制图 › 智能制图」从 `/roadmap/smart-image` 换成 `/smart-images`，占位路由随 `roadmapEntries` 自动消失。

### 验证

- 新增 [SmartImageIntegrationTest](../backend/src/test/java/cn/itence/geo/graphics/SmartImageIntegrationTest.java) 4 项：端到端（2 张、短文入描述资源并带分类、结算 4 算粒、钱包 96/0、素材来源 `TEMPLATE`）、分类无标题拒绝、模板归档拒绝、已完成任务补跑拒绝。
- 后端全量 208 项通过（真实 MySQL 8.0.35 + S3）；前端 `vue-tsc` 与 `vite build` 通过；服务已重启，`geo_matrix` 迁移到 V24。

## 2026-12-10 · B2：文本资源分类、素材批量下载与授权到期提醒（V23）

按[导航功能缺口盘点](./导航功能缺口盘点.md)的 B2 批次推进：文本资源补上业务分类（智能制图的前置条件），素材库补批量打包下载，矩阵账号把已有的授权到期数据做成页面内联提醒。不新增第三方依赖，也不改用既有接口语义。

### 文本资源分类（G03，V23）

- V23 给 `text_resource` 加 `category`（≤64 字、可空）与 `(tenant_id, project_id, kind, category, status)` 索引；历史数据与 AI 产物默认未归类。
- 接口：`GET /text-resources` 增加 `category` 过滤；新增 `GET /text-resources/categories` 返回已有分类（按项目与类型去重）；新增 `PATCH /text-resources/{id}/category` 归类（传空串即清除）；`POST /text-resources` 接受 `category`。归类限项目运营或租户管理员。
- 分类只影响维护视角：组稿与发布仍按分组取内容，[PublishMaterialGroups](../backend/src/main/java/cn/itence/geo/publishing/PublishMaterialGroups.java) 显式传 `category = null`。
- 管理端 [TextResourcesView](../frontend/src/views/TextResourcesView.vue)：加分类筛选、表格「分类」列、行内「归类」抽屉式对话框，新建时可直接输入新分类（`allow-create`）。

### 素材批量下载（G04）

- 新增 `POST /api/v1/media-assets/batch-download`：先校验归属、状态（`READY`／`ARCHIVED`）与总量（最多 50 个、合计 ≤300MB），再流式写 ZIP；条目按选择顺序编号 `media/01-原名.png`，扩展名以入库实际类型为准，未知类型回退文件名后缀。
- [MediaService](../backend/src/main/java/cn/itence/geo/media/MediaService.java) 拆成 `prepareBatchDownload`（校验与清单）与 `writeBatch`（写流），先校验后打包，避免写到一半才发现素材不可访问。
- 管理端素材库在「批量重算派生」旁加「批量下载（N）」，复用 `requestZip` 走 Blob 下载。

### 授权到期提醒（G05 部分）

- 矩阵账号页按与 `GET /monitoring/notifications` 一致的等级口径计算提醒：已撤销、非 `ACTIVE` 一律列入；生效中的只在到期日落入 7 天窗口时列入。页面顶部提示需要处理的账号，表格「授权」列加剩余天数标签（今天到期／剩 N 天／已过期）。
- 代理配置与私信入口不在本轮范围，跟随 G06 一并开放。

### 验证

- 新增 [TextResourceCategoryIntegrationTest](../backend/src/test/java/cn/itence/geo/creation/TextResourceCategoryIntegrationTest.java) 2 项（分类存取、筛选、归类与清除；超长拒绝）与 [MediaBatchDownloadIntegrationTest](../backend/src/test/java/cn/itence/geo/media/MediaBatchDownloadIntegrationTest.java) 2 项（ZIP 条目与命名、空选择与跨项目拒绝）。
- 后端全量 204 项通过（真实 MySQL 8.0.35 + S3）；前端 `vue-tsc` 与 `vite build` 通过；本机 API 与 Worker 已重启，`geo_matrix` 迁移到 V23。

## 2026-12-10 · AI 图片创作（P1 补齐，V22）

补齐 P1 唯一没有实现页面的菜单入口「AI 图片创作」。此前图片生成只是「AI 一键创作」的 IMAGE 子任务，必须绑定知识库、品牌名与业务词，做不了独立的文生图与图生图。本轮新增独立请求与队列，算粒计价与素材入库口径与创作保持一致。

### 数据与接口（V22）

- 新增 V22 `image_generation` 与 `image_generation_job`：请求保存提示词、反向提示词、规格、张数、分组、参考图与算粒预占；任务单请求一条，带 `attempts`、`available_at` 与 `lease_until`，租约过期可被其他 Worker 收回。
- `cn.itence.geo.creation` 下新增 [ImageGenerationService](../backend/src/main/java/cn/itence/geo/creation/ImageGenerationService.java)（校验、预占、补跑）、[ImageGenerationController](../backend/src/main/java/cn/itence/geo/creation/ImageGenerationController.java)、[ImageGenerationProcessor](../backend/src/main/java/cn/itence/geo/creation/ImageGenerationProcessor.java)（出图与上传）、[ImageGenerationPersistence](../backend/src/main/java/cn/itence/geo/creation/ImageGenerationPersistence.java)（入库、结算、退回）；[ImageGenerationWorker](../backend/src/main/java/cn/itence/geo/creation/ImageGenerationWorker.java) 只在 `worker` profile 轮询，`FOR UPDATE SKIP LOCKED` 认领。
- 接口：`POST /api/v1/image-generations`（`projectId`、`prompt`、`negativePrompt`、`spec`、`mode=TEXT2IMG|IMG2IMG`、`count` 1～10、`referenceAssetIds` ≤3、`groupId`）、`GET /image-generations?projectId=&limit=`、`GET /image-generations/{id}`、`POST /image-generations/{id}/retry`。
- 校验：提示词 1～1000 字；规格 `宽x高` 且边长 200～2048；图生图必须带 1～3 张同项目 READY 图片素材，文生图不接受参考图；分组必须属于该项目；余额不足返回 `GRANULE_INSUFFICIENT`。

### 出图与账务

- [ImageModel](../backend/src/main/java/cn/itence/geo/creation/ImageModel.java) 增加带参考图的重载（默认实现忽略参考图）；`StubImageModel` 有参考图时按 cover 缩放铺满画布再叠加纹理并留白边，图生图在本地也能产出可辨识成品；解码失败的参考图回退渐变，不阻断整批。
- 产物写 `media_asset`（来源 `AI`，`creation_job_id` 为图片任务号，`output_no` 唯一），未指定分组时按请求号自动建「AI 图片-xxxxxxxx」分组并排队派生。
- 账务按尝试记账：提交时按张预占；每次完成按新增张数结算、其余退回；失败整笔退回；补跑只重新预占缺失张数。业务键带尝试序号，重复完成不会重复扣费。

### 管理端

- 新增 [AiImageView.vue](../frontend/src/views/AiImageView.vue) 与 [api/imageGeneration.ts](../frontend/src/api/imageGeneration.ts)：左表单（提示词、反向提示词、文生图/图生图、规格预设、张数、分组、参考图多选）、右结果（状态、已入库张数、预占与结算、成品网格缩略图），下方最近 20 条提交记录与补跑；有进行中任务时每 3 秒自动刷新。
- 菜单「AI 图片与制图 › AI 图片创作」从 `/roadmap/ai-image` 换成 `/ai-image`，占位路由随 `roadmapEntries` 自动消失。

### 验证

- 新增 [ImageGenerationIntegrationTest](../backend/src/test/java/cn/itence/geo/creation/ImageGenerationIntegrationTest.java) 5 项：文生图端到端（2 张 512×512、结算 20、钱包 80/0、产物来源 AI 且已分组）、图生图参考图校验、张数与跨项目分组校验、余额不足、失败补跑不重复扣费。
- 后端全量 200 项测试通过（真实 MySQL 8.0.35 + S3 兼容存储）；前端 `vue-tsc` 与 `vite build` 通过。

## 2026-12-10 · 导航缺口盘点与运行监控入口

按导航逐条核对菜单落点与后端端点，把"接口已交付、导航没有入口"的监控能力接出来；同时把剩余缺口的范围、依赖与施工顺序写成 [导航功能缺口盘点](./导航功能缺口盘点.md)。本轮只动前端，不改数据库与接口。

### 运行监控（G09，新增菜单）

- 平台管理新增"运行监控"入口（`/monitoring`，`adminOnly`，路由守卫按租户管理员拦截），页面 [MonitoringView](../frontend/src/views/MonitoringView.vue) 直接消费既有 `GET /api/v1/monitoring`，不新增后端代码。
- 指标区：到期未执行（`queueBacklog`）、最老延迟（按秒格式化为分/时）、待确认与待人工、阻塞、尝试失败率、已发布数。
- 分区：发布项状态分布（状态中文映射，未知状态回落原值）、创作子任务（总数/待处理/失败/失败率，附"待处理不为 0 说明 Worker 未启动"的判读提示）、素材派生队列（含最老等待）、渠道回调事件（总数/已归并/待归并）、账号与算粒、恢复累计。
- 恢复演练：`POST /api/v1/monitoring/recovery/drill`，二次确认后执行，回显释放租约、超时转待确认、重排队、回调归并、剩余与尝试计数修复六项数量，完成后自动刷新指标。
- 账务核验：`GET /api/v1/monitoring/recovery/verify`，只读，展示钱包与重算余额、流水条数、已确认作品数与尝试计数不一致项；不一致时给出警告而不是静默通过。
- 非管理员只读：演练按钮禁用，核验可用；未选项目时整页显示空状态，不发请求。

### 盘点结论（写入文档，未在本轮实现）

- 28 个菜单叶子中 22 个有真实页面，6 个仍是 `/roadmap/*` 占位：智能体中心、AI 图片创作、智能制图、私信聚合、自动回复、快速成片。
- P1 只差"AI 图片创作"独立入口：`IMAGE` 子任务、`StubImageModel`、算粒按张计价、产物入素材库均已具备，缺的是不依赖知识库的提交入口与图生图/参考图入参。
- P3 五项中没有一项有数据库表；`delivery` 包只有 `package-info.java`。
- 另有 3 处页面内功能点缺口：文本资源无分类维度（阻塞智能制图）、素材库无批量下载、矩阵账号无通知/代理/私信入口。

## 2026-12-09 · ST-03 收尾（CI 与分支策略）、素材分页与派生队列

本轮把计划里不依赖平台凭据的待办往前推：ST-03 剩下的 CI 与分支策略落地；素材库补上游标分页；素材派生（缩略图、压缩版、视频封面帧）从上传响应里挪进 Worker 队列，批量重算也只排队。不引入 Docker，不新增第三方依赖。

### 持续集成与分支策略（ST-03）

- 新增 [.github/workflows/ci.yml](../.github/workflows/ci.yml)：三个作业——后端（单元 + 集成，用托管镜像**自带**的 MySQL 8.0 建 `geo_matrix_test`）、前端（`npm ci` + `vue-tsc` + `vite build`）、第三方依赖许可扫描；推到 `main`、对 `main` 的 PR 与手动触发，同一分支旧运行自动取消，失败时归档 surefire 报告与 `THIRD-PARTY.txt`。
- "不使用 Docker"同样约束流水线：不声明 `services:` 容器，数据库用镜像预装实例；S3 相关用例在 CI 自动跳过（缺 `GEO_S3_*` 即跳过），因此 **CI 绿灯不等于 S3 用例已过**，发布前仍以本机全绿基线为准。
- 新增 [`scripts/license-scan.mjs`](../scripts/license-scan.mjs)（无第三方依赖）：后端读 Maven 许可插件生成的 `THIRD-PARTY.txt`（读 effective pom，能继承父 pom 声明），前端读 `package-lock.json`；GPL／AGPL／SSPL／CPAL／OSL／EUPL／RPL／APSL／Commons Clause 判失败；带 Classpath／Universal FOSS 例外的 GPL 与 LGPL／MPL／EPL／CDDL 单列放行；未识别许可只提示不失败，避免元数据缺失卡住流水线。
- 新增 [.github/pull_request_template.md](../.github/pull_request_template.md)：验证凭证、风险回滚、Docker 与许可检查项。
- 新增 [分支策略与持续集成](./分支策略与持续集成.md)：分支模型与 `main` 保护规则、提交与发布标签、三个作业的口径、许可处置决定（MySQL 驱动 GPLv2+FOSS 例外、logback 双许可、jcodec 未声明）、本地等价命令与常见失败排查。

### 素材列表游标分页

- `GET /api/v1/media-assets` 新增 `beforeId` 与 `limit`：按 `(created_at, id)` 倒序 keyset 翻页，`limit` 夹在 1～200（默认 200）；游标必须是本项目素材，否则 400 "分页游标无效"；不返回总数，列表取满即用最后一条的 `id` 继续翻页。
- V19 迁移 `idx_media_asset_page (tenant_id, project_id, created_at, id)`：不分状态翻页命中的索引不再缺 `id` 而退化成文件排序；只加二级索引，不改表结构。
- `MediaRepository` 保留五参重载给组稿等内部场景（整组素材不分页），接口侧仍受上限约束。
- 管理端素材库改游标翻页：每页 50、多取一条判断是否还有下一页、切项目或改筛选回到第一页。

### 素材派生移入 Worker（V20）

- 新增 V20 `media_processing_job`：任务带租约、尝试次数、可认领时间与失败原因；`active_key` 生成列加唯一索引，保证同一素材同时只有一个未完成任务，重复提交复用已有任务。
- 上传完成只做对象校验与 `READY` 置位，随后排一个 `DERIVE` 任务；`POST /media-assets/{id}/variants` 与批量接口排 `REGENERATE`。排队时给派生行写 `PENDING` 占位，已有可用派生保留，重算期间旧图继续可读。
- 新增 `MediaDerivation`（派生唯一实现：图片两档、视频封面帧）与 `MediaProcessingProcessor`；`MediaProcessingWorker` 只在 `worker` profile 轮询，`FOR UPDATE SKIP LOCKED` 认领、租约过期收回重排、失败线性退避，超过次数上限置 `FAILED` 且可再次提交。
- 配置新增 `GEO_MEDIA_PROCESSING_*`（轮询 2000ms、单批 5、租约 120s、重试 3 次、退避 60s）；`/api/v1/monitoring` 增加 `media` 指标（待处理、处理中、失败与最老待处理延迟）。
- 管理端：上传提示改为"派生处理中"，预览弹窗对未完成派生显示"生成中…"，单条与批量重算提示改为"已提交重算任务"；视频封面未就绪时缩略图接口返回"封面帧生成中，请稍后重试"。

### 素材批量重算派生（排队口径）

- `POST /api/v1/media-assets/variants/regenerate`：单次 1～100 个素材，逐条隔离失败。未入库或非图片视频计入 `skipped`；不存在或不属于该项目计入 `failures`；返回 `requested/queued/skipped/failures`，写 `media.variant.batch_queued` 审计。
- 管理端素材表加多选（只有 READY 的图片与视频可勾选）与"批量重算派生（N）"按钮，结果按排队／跳过／失败提示，失败附首条原因。

### 模板制图（P3，V21）

- 新增 V21 `image_template` 与 `image_template_version`：模板保存画布尺寸与状态，布局按 `revision` 追加不可变快照，渲染按版本取参数。
- 新增 `graphics` 模块：[TemplateLayout](../backend/src/main/java/cn/itence/geo/graphics/TemplateLayout.java) 校验背景色与 1～6 个文本槽位（相对坐标、字号、颜色、对齐、字重、最大行数与行距，越界统一 400）；[TemplateRenderer](../backend/src/main/java/cn/itence/geo/graphics/TemplateRenderer.java) 用 Java2D 绘制，按字符换行、超行截断；[ImageTemplateService](../backend/src/main/java/cn/itence/geo/graphics/ImageTemplateService.java) 负责建模板、改布局、归档与渲染。
- 接口：`GET|POST /api/v1/image-templates`、`GET|PATCH /api/v1/image-templates/{id}`、`GET .../{id}/versions`、`POST .../{id}/render`（`titles` 每标题一张 ≤20，或 `count` 同文案 1～10 张，可指定输出分组）。
- 渲染产物以来源 `TEMPLATE` 入素材库（`MediaRepository.insertGeneratedAsset`），并自动排队派生；字体用 JDK 逻辑字体 SansSerif，不内嵌商用字体，渲染不调用模型、不计算粒。
- 管理端新增[模板制图页](../frontend/src/views/TemplateImageView.vue)：模板列表、新建/编辑（槽位逐项可调）、单张或按标题批量渲染、结果缩略图；菜单入口从规划占位改为真实页面。

### 审核修复（未提交改动复核）

- 队列状态写入加"认领次数"守卫：`complete`/`fail` 只在 `status = 'RUNNING' AND attempts = 本次认领值` 时生效。此前租约过期被其他 Worker 重新认领后，旧 Worker 的完成或失败写入会覆盖新一次尝试的结果（可能把 READY 改成 FAILED）。
- 模板改名撞已有名称返回 409（此前唯一键异常直接 500）；模板列表的状态取值非法时返回 400。
- 渲染时描述与品牌名允许留空（只有标题也能出图）；布局里的数字字段传字符串等非法类型时返回 400，不再静默取默认值。
- 视频封面解析失败时缩略图接口返回"封面帧生成失败：原因"，与"生成中"区分，避免一直提示重试。
- 管理端：编辑模板时画布尺寸不可改（此前可改但保存不生效）、切换模板清空上次渲染结果、单选框改用 `value`、颜色清空时回落默认色、页面文案错字修正。
- `.gitignore` 里遗留的 `.github/` 规则已移除——它会连 CI 工作流一起排除在提交之外。
- 修复后复跑：`Tests run: 195, Failures: 0, Errors: 0, Skipped: 0`；前端 `npm run build` 通过；新增断言覆盖归档语义、模板改名 409、只标题渲染、封面失败提示、布局数字类型校验、文件名筛选、续租守卫与像素预算。

#### 风险项修复（同日第二轮）

- 队列续租：新增 `extendLease`，处理每个任务前按本次认领续一次租；批量认领时后面的任务不会因排队超过租约而被重复派发（写状态已有认领次数守卫，本轮补续租与"旧尝试不能续租"的用例）。
- 渲染资源上限：单次渲染像素总量不超过 2400 万（20 张 1080² 约 2300 万，2048² 只能少量出），超限返回 400；服务内用 2 个渲染槽位限并发，忙时返回 409"渲染任务较多"。
- 渲染客户端：超时放宽到 180 秒并带 `Idempotency-Key`，避免默认 20 秒超时后重试造成重复入库。
- 素材选择不再隐性截断：`GET /api/v1/media-assets` 新增 `name` 文件名包含筛选（`LOCATE` 不解释通配符，最长 64 字符）；稿件编辑器的素材选择器改为远程搜索（每次 100 条、结果与已加载项合并），素材库列表加防抖搜索框，不再依赖"一次拉 200 条"。
- 许可扫描：CI 的前端扫描加 `--include-dev`，基线更新为 123 项（含开发依赖）全部放行。
- 新增断言：文件名筛选与超长关键字、续租守卫、像素预算。

### 验证

- `mvn -o test`（本机 MySQL 8.0.35 `127.0.0.1:3307` + s3proxy `127.0.0.1:19000`）：`Tests run: 195, Failures: 0, Errors: 0, Skipped: 0`；Flyway V20→V21 无警告。
- 新增单元 6 项（布局校验、渲染尺寸/背景/换行截断）；新增集成 5 项（队列口径 3、模板制图 2）；派生与批量用例改为排队口径。
- 前端 `npm run build`（含 `vue-tsc --noEmit`）通过。
- 无头 Chrome 走查（独立库）：素材库 55 个素材分 50+5 两页、批量重算排队；异步派生"生成中…→ Worker → 规格显示"；模板制图新建模板 → 单张渲染 → 按标题批量 3 张，缩略图正常，零运行时错误。
- 许可扫描基线：后端 96 项（放行 87、例外/弱传染 7、未识别 2、违规 0），前端 123 项（含开发依赖）全部放行。
- 遗留：CI 的远端保护规则需要在 GitHub 仓库设置里勾选，首次流水线运行结果待回填；真实渠道实发与终端客户端仍待平台材料；智能制图、智能体、私信与混剪仍为规划占位。

## 2026-12-08 · 审核修复：终端执行与原生定时的异常路径

对未提交改动的审核结论逐条落地。修的是"异常路径丢数据 / 丢口径"，不改变正常链路的行为。

### 交付导出口径

- `PublishRecordQuery.source` 补齐 `TERMINAL`（终端执行）与 `SERVER_ON_DUE`（服务端到点，本地模拟），未知模式不再被标成"模拟执行"。此前终端发布的项在交付 CSV 的来源列与来源×状态计数里被算作本地替身。

### 原生定时：平台已排期却没接上本地

- `PreviewRepository.setPlatformPlan` 改为返回更新行数。提交成功后若该项已不在 `DISPATCHING`（租约过期被恢复扫描转待确认、计划被停止等），不再无条件把尝试写成 `SUBMITTED`。
- 新增 `markPlatformOrphan`：把平台排期标识补写进发布项、转待确认并把原因写进 `last_error`；同时 `log.error` 记录发布项与平台标识。此前这种情况下平台侧已有排期、本地既查不到也撤不了，还会被当成"未发出"重新提交。
- 停止计划的撤销扫描改为按 `GEO_PUBLISH_NATIVE_QUERY_INTERVAL_SECONDS` 退避（复用 `last_query_at`）：渠道不支持撤销或撤销失败时不再每 15 秒重写同一条 `last_error`，头部积压项也不会饿死后面的项。

### 终端执行

- 新增 `POST /api/v1/publish-attempts/{attemptId}/extend`：发布耗时超过租约时续租，只延长 `lease_expires_at`，不改状态、不增尝试、不改业务键；租约代数不符、计划不在进行中或尝试已不在提交中返回 409。此前租约（默认 300 秒）到期即转待确认，设备后到的回传一律 409，成功的发布事实会丢。
- 版本号与平台名按列宽收敛：新增 `ExecutorCodes.sanitizeVersion`（只保留 `[0-9A-Za-z._+-]`，截断 32 字符），配对与心跳都过一遍；平台名只保留大写字母、数字与下划线，空值回落 `OTHER`。此前超长或带分隔符的取值在严格模式下触发 1406，请求直接 500。
- 版本比较不再抛解析异常：数字段超过 9 位按上限处理（设备可控输入）。
- 心跳去掉未使用的 `state` 入参（在线由心跳时间判定），并把版本过低的原因写入设备的 `last_error`；`touchHeartbeat` 不再每轮清空 `last_error`，执行终端页的"最近错误"列从此有内容。
- 配对时回填 `executor_device.pair_code_id`（此前恒为 NULL），与配对码侧的 `device_id` 互为追溯。
- 去掉 `updateGrants` 里嵌套的 `TransactionTemplate`（外层已有事务），并移除随之无用的字段与导入。

### 管理端

- 发布记录的"重试"放开 `RETRY_WAIT` 与 `BLOCKED`，"跳过"与"批量重试"补上 `BLOCKED`。此前设备上报阻塞后，页面上没有任何重排队入口，只能手工调接口。

### 测试

- 新增单元 2 项：版本归一化（截断与字符过滤）、超长数字段不抛异常（`ExecutorCodesTest` 4→6）。
- 新增集成 2 项：两台终端并发认领只有一方拿到（`FOR UPDATE ... SKIP LOCKED` 的真正证据，此前"双设备"用例是串行的）、发布中可续租且回传后不能再续租（`TerminalExecutionIntegrationTest` 6→8）。
- 删除与 `post` 同体的 `postRaw` 死代码。

### 验证

- `mvn -o -f backend/pom.xml test`（本机 MySQL）：`Tests run: 178, Failures: 0, Errors: 0, Skipped: 16`。
- 不配置数据库：`Tests run: 178, Skipped: 88`，执行的 90 项全过。
- 受影响的集成套件单独复跑：Terminal 8、PlatformNative 3、Batch 3、Preview 12、Monitoring 3、PublishExecution 4、PublishPlanDraft 8 全过。
- 前端 `npm run typecheck` 与 `npm run build` 通过。

### 遗留

- 撤销设备不作废已签发未使用的配对码：作废会误伤同一项目里其他人的配对会话，是否按项目或按操作者作废需产品决定，暂按"配对码只在签发人视图可见、15 分钟内有效"处理。
- 平台已排期但本地租约早已失效、且该项已被人工重试的情况下，`markPlatformOrphan` 因状态守卫不会覆盖（只留 `log.error`）；彻底解决需要给发布项加"平台侧已排期"独立标记，随 P3 一起做。
- 监控的"需人工介入"计数仍是无日期上界的桶聚合（按项目全量扫），量级上来后再改成按状态走 `idx_item_due`；本次不动口径，避免计数与列表定义漂移。

## 2026-12-08 · 账号最小发布间隔（S2 预览与确认补齐）

计划新增"账号最小间隔"：预览标出同账号相邻两条发布项间距不足的候选，确认时复核。对应设计文档 8.1（允许分配每账号发布间隔）、8.2（标出间隔过短）与确认时"核对现存有效项的时段与最小间隔"，关闭 S2 待验收项里的"账号最小间隔策略"。

### 数据

- 无迁移。排期规则存于 `publish_plan.schedule_json`，`PlanSchedule` 增 `minIntervalMinutes`（1～1440，留空不限制），三种排期方式（立即、单次、周期）都可设置；版本快照随之带上该字段。

### 处理

- 间距判定为纯函数 `PlanExpansion.tooClose(a, b, minutes)`：间距小于最小间隔才算冲突，恰好等于视为满足；未设置（≤0）恒不冲突。
- 预览：`accountConflict` 在时点占用之后、额度之前判定。计划内按时间顺序贪心——冲突的候选不占用时段，所以 10:00、10:10、10:30 设 15 分钟时只标 10:10，10:30 仍可发布。
- 跨计划：现存有效发布项的查询窗口两端各外扩一个最小间隔，首日零点之前、末日之后的相邻项也能看到（跨零点场景）。额度按"同一天"计数，不受外扩影响。
- 确认：复用同一判定，且在锁账号之后读取现存项，预览后被其他计划占到临近时点的返回 409 `PREVIEW_STALE`，重新预览可见冲突。
- `Reservations` 的时段集合由 `HashSet` 改为按账号分组的时间有序树，判定用 floor/ceiling 取相邻项，避免逐个比较。

### 接口

- `POST /publish-plans`、`PATCH /publish-plans/{id}` 的 `schedule.minIntervalMinutes`；超出范围返回 400"每账号最小发布间隔需在 1 到 1440 分钟之间，留空表示不限制"。
- 预览候选新增冲突码 `INTERVAL_TOO_SHORT`，消息形如"与同账号相邻发布项（10:00）间距 10 分钟，小于每账号最小间隔 15 分钟"。

### 管理端

- 计划表单新增"账号最小间隔"（数字框，留空不限制，上限夹到 1440），提示写明它与"间隔"（生成时点的间隔）的区别。标签用 6 个字，7 个字会在 108px 的标签列折行。
- 计划列表的排期摘要追加"每账号间隔 ≥ N 分钟"。
- 预览汇总标签由英文冲突码改为中文名（间隔过短、时点已占用、额度不足、账号不可用、发布已关闭、时点已过、缺少稿件、素材不可用、文案不足、图片不足），未知码原样显示。

### 验证

- `mvn -o -f backend/pom.xml test`（本机 MySQL 3307 + s3proxy）：`Tests run: 174, Failures: 0, Errors: 0, Skipped: 0`（基线 164 + 新增 10）。
- 新增单元 4 项：三种排期方式都保留该字段、0 与 1441 被拒；间距判定的对称与边界（14 分钟冲突、15 分钟放行、未设置不冲突）。
- 新增集成 6 项（真实 MySQL）：计划内贪心（3 个时点只标中间一个，确认后落 10:00 与 10:30）、未设置时候选相邻不冲突、跨计划前后两侧（已有 10:00，则 09:50 与 10:05 冲突、10:15 可发布）、跨零点（前日 23:55 与次日 00:05）、预览后确认复核（返回 409 `PREVIEW_STALE` 且不落发布项）、草稿拒绝越界值。
- 前端 `npm run build`（vue-tsc + vite）通过。
- 无头 Chrome 走查发布计划页：新建弹窗显示该字段与提示，默认留空，输入 45、超上限夹到 1440、清空均正常；对既有草稿改为 30 并保存后列表摘要显示"每账号间隔 ≥ 30 分钟"，预览弹窗汇总标签显示中文"账号不可用 × 1"；零运行时错误。截图 `.local/min-interval-form.png`、`.local/min-interval-preview.png`。

### 遗留

- 间隔是计划级的，没有账号级或租户级默认值；未设置的计划不限制。是否给租户一个保守默认值，随 D06（额度默认值）一起定。
- 只在预览与确认时判定；失败项重试、人工回执等后续动作不再复核间隔。
- 页面走查用的是开发库里既有的草稿"幂等计划"（项目"甲"）：冒烟给它增加了 4 个版本（改间隔两次、还原两次），排期已还原为原样。

## 2026-12-02 · 工作台与基础交付导出

- 工作台按项目和租户日期显示发布概况、当日发布项及账号状态。卡片跳转同日期和状态分类的明细。成功按回执确认时间计，其他项按计划时间计，模拟结果单列。
- 发布记录增加日期筛选、试发标记和游标分页。审核人员与租户管理员可导出含汇总和作品凭证的 CSV。导出记录日期口径与条数，每次请求复核项目权限。
- 117 项既有测试、前端生产构建通过。本机 MySQL 接口联调覆盖跨零点、人工与模拟成功、重复回执、翻页、CSV 日期范围和权限撤销。登录后页面流程待验收。

## 2026-12-01 · 创作模板冻结与失败补跑

- 创作请求沿用 V6 字段记录五类提示词的模板 ID 和版本。调用方可指定同项目或系统模板的具体版本。Worker 在执行和补跑时读取该版本，管理端创作历史可查版本。
- 在独立本机 Worker 中禁用 S3，标题、话题和描述仍可入库，图片失败后退回 20 算粒。更新知识库和图片模板后恢复对象存储，只补齐两张图片，原文案和版本保持可查，整笔请求累计结算 25 算粒。
- 使用独立 MySQL 8.0.35 和 S3 兼容服务复测，117 项回归和前端生产构建通过。

## 2026-12-01 · 资源组稿、排期并发与计划控制

- 图文计划可选择图片、标题、话题和描述四类分组。同项目的可用素材按入库顺序分配，预览显示配图需求、可用数和未分配数，并可分页读取稿件快照。
- 确认由服务端检查计划版本、预览时效、明确接受的跳过项和当前资源状态。资源组稿由审核人员或租户管理员确认，同时保存稿件版本、审核和发布项。成功响应与确认一并提交，重放前重新检查项目权限。
- 同账号按租户时区的计划日统计额度，再校验跨计划的同一时点占用。已跳过和已取消的项释放占用。计划确认、人工回执与控制操作沿用 V12 表结构。
- 暂停后 Worker 停止认领，恢复后处理到期项。停止取消尚未开始的项，已提交和待确认项保留。人工模式保留暂停或停止前已经到期的回执入口。平台原生定时和终端入口标记为待接入。
- 本机 MySQL 8.0.35 与 S3 回归通过 117 项，前端构建通过。接口联调覆盖 A02、A06、历史快照、并发额度、过期后幂等重放与访问复核、14 天批次首日回执及独立 Worker 的计划控制。

## 2026-12-01 · 人工交付素材包与回执

- 发布记录将已到点的人工发布项显示为「待人工处理」，支持按该状态筛选。此状态在查询时计算，无需新增数据库迁移。
- 素材 ZIP 按排期时冻结的稿件版本生成，包含标题、话题、正文、推广区域以及按稿件顺序排列的原始素材。项目成员可以下载，已经归档的历史原件仍可随包读取。
- 回执只能在到点后登记。已发布须填写作品 ID 或 HTTP(S) 凭证链接，未发布须填写原因。同一计划内的人工回执、重试与跳过串行处理，回执记录保留尝试序号和操作者审计。
- 本机 MySQL 8.0.35 与 S3 上 117 项既有测试通过，前端类型检查和生产构建通过。接口联调覆盖历史稿件、ZIP 内容、项目隔离、回执校验与并发提交。登录后的页面流程待验收。

## 2026-12-01 · 视频规格与封面帧（V12，S3 第二步）

视频素材从"只看文件大小"变成能读出时长与分辨率、并带封面缩略图，素材库对视频也能预览。

### 数据（V12）

- `media_asset` 增 `duration_ms`（图片为空）。
- 封面帧复用 `media_variant` 的 THUMBNAIL：对象键 `{projectId}/derived/{assetId}/cover.jpg`，宽高与字节数照常记录。

### 处理

- `VideoProbe`（纯 Java）：
  - 直接解析浏览器盒子的 `mvhd`（timescale、duration，兼容 v0/v1）与第一个非零尺寸的 `tkhd`（16.16 定点），得到时长与分辨率；
  - 用 jcodec 在「1 秒或半片长取小」的位置抽一帧作为封面；
  - 解析失败返回 null，不抛异常。
- `ImageVariantProcessor.fromImage` 复用同一套缩放与 JPEG 编码，封面按缩略图规格（最长边 320）输出，实测 720×1280 视频得到 180×320、3KB。
- 入库完成后：能解析的视频写入时长与分辨率；封面抽不到时记一条 `THUMBNAIL FAILED`，**不阻断入库**。
- 规格上限（开发期保守值，可配）：时长 ≤ `geo.media.max-video-duration-seconds`（默认 300 秒）、分辨率 ≤ 4096；超限在完成入库时直接 400。

### 接口

- `GET /media-assets/{id}/thumbnail` 现在对视频返回封面 JPEG；`GET .../variants` 显示封面规格；`POST .../variants` 支持视频重算封面。
- 素材列表响应增 `width` / `height` / `durationMs`。

### 管理端

- 素材库对视频显示时长（`0:02`），「预览」打开封面帧并在标题里标注「封面帧 · 0:02」；视频只列缩略图一档，不再提供图片压缩版入口。

### 验证

- `mvn -f backend/pom.xml test`：**117 项通过**（新增单元 2：现场编码 1 秒 MP4 读出 640×360 与封面、非视频返回 null；新增集成 1：上传 MP4 → 时长 2000ms/720×1280、封面 READY 180×320、缩略图内联可读、重算成功；另有既有视频用例改为断言「封面失败可重试」）。
- 真实上传：生成 2 秒 720×1280 MP4（611KB）→ 完成入库 `READY`、`durationMs=2000`、封面 `180×320 3KB`、缩略图接口 3.5KB JPEG。
- 前端 build 通过；无头浏览器视频行显示 `0:02`、预览弹窗渲染封面与规格，零运行时错误。
- 截图：`.local/video-preview.png`。

### 修掉的缺陷

- `mvhd` 字段偏移按"盒子起点"算，实际拿到的是 tag 位置，导致时长恒为 0（封面正常但时长读不出）；改为 `+16/+20`（v0）与 `+24/+28`（v1），两个用例同时转绿。

### 遗留

- 只识别 MP4/MOV 家族；WebM/MKV 会记封面失败。不做编解码校验（codec profile／码率）。
- 时长上限只在能解析时生效；解析不了的文件仍可入库（仅封面失败），严格拒收要等格式白名单确认。
- 没有转码、压缩与多码率；抽帧在 API 请求线程内同步执行，长视频应移到 Worker。
- 视频互动数据（播放/点赞）仍未采集。


## 2026-12-01 · 素材派生与预览下载（V11，S3 第一步）

素材从"只能看元数据"变成可预览、可下载：图片入库后自动生成缩略图与压缩版，列表内联预览，原件与派生都能拿到短期签名地址。

### 数据（V11）

- `media_variant`：素材 + 类型（THUMBNAIL／COMPRESSED）唯一，记录对象键、类型、宽高、字节数与状态；失败也落一条，便于排查与重算。

### 处理

- `ImageVariantProcessor`（纯 JDK ImageIO）：缩略图最长边 320、压缩版最长边 1080，输出 JPEG（质量 0.8／0.82），透明图先铺白底，小图不放大。
- 入库完成（直传校验通过或 API 中转上传）后自动派生；派生失败只记 `FAILED` 与原因，**不影响素材入库响应**。
- 历史素材可 `POST /media-assets/{id}/variants` 重算；同一派生覆盖写，不会产生重复行。
- 存储端口补 `presignGet`（下载签名）与 `read`（服务端读取字节），下载有效期由 `geo.storage.download-ttl-minutes` 控制（默认 15 分钟）。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/media-assets/{id}/variants` | 生成/重算派生（仅图片，且需 READY） |
| GET | `/media-assets/{id}/variants` | 派生列表与规格 |
| GET | `/media-assets/{id}/download?kind=ORIGINAL\|THUMBNAIL\|COMPRESSED` | 短期下载地址 |
| GET | `/media-assets/{id}/thumbnail` | 缩略图字节（`private, max-age=300`），无派生时按需生成 |

### 管理端

- 素材库每行新增「预览 / 下载 / 重算派生」：预览弹窗用一次性对象地址显示缩略图并列出缩略图与压缩版规格；下载走签名地址；非图片素材不显示预览与派生入口。

### 验证

- `mvn -f backend/pom.xml test`：**114 项通过**（新增单元 4：尺寸上限、不放大、非图片判定；新增集成 3：入库自动派生 + 缩略图读取 + 下载链接、视频无派生且拒绝重算、素材不存在 404）。
- 真实存储回填：3 个历史图片素材各生成 `1080×1080 46–49KB` 压缩版与 `320×320 9–10KB` 缩略图；缩略图接口返回 `image/jpeg` 9.9KB；下载签名指向 `/derived/…/compressed.jpg`。
- 前端 build 通过；无头浏览器预览弹窗显示 320×320 图像与两行规格，零运行时错误。
- 截图：`.local/media-preview.png`。

### 修掉的缺陷

- 缩略图高度断言按四舍五入写了 214，实际 `600 × 320/900` 取整为 213；修正测试期望。

### 遗留

- 视频仍只有类型/体积校验：时长、分辨率、封面帧与转码都没有做。
- 只输出 JPEG 单规格，没有 WebP/AVIF、智能裁剪、水印与批量重算任务。
- 缩略图经 API 中转读取（本地无桶跨域），生产应改走 CDN 或签名直连。


## 2026-12-01 · 发布执行器与发布记录（V10，S2 收口）

发布项不再只是"待发布"：自动通道由 Worker 到点认领投递，人工通道在记录页回执；每次执行留尝试记录，终端状态回算计划。

### 数据（V10）

- `publish_item` 增 `claimed_at`、`finished_at`，`last_error` 放宽到 500，增 `(status, scheduled_at)` 索引。
- `publish_attempt`：逐次尝试（号码、结果、平台凭证号、回执地址、备注、错误、起止时间），`(item_id, attempt_no)` 唯一。

### 执行

- 通道抽象 `PublishGateway`，本地 `StubPublishGateway` 返回可追溯凭证与回执地址；`geo.publish.provider=stub` 切换，接真实平台只换实现。
- `PublishExecutor` 只在 worker profile 运行，每 2 秒认领一批：`status=PENDING AND scheduled_at<=now AND 计划 mode<>MANUAL`，`FOR UPDATE SKIP LOCKED` 认领后先置 `RUNNING`。
- 成功后写 attempt（SUCCEEDED + 凭证/回执）置 `SUCCEEDED`；异常或通道失败写 FAILED + 错误置 `FAILED`。
- 计划状态回算：还有未结束项 → `ACTIVE`（有运行中）或 `SCHEDULED`；全部结束 → `COMPLETED`。

### 人工交付与救济

- `POST /publish-items/{id}/receipt`：仅 MANUAL 计划的发布项可登记回执（自动通道返回 400），结果 SUCCEEDED/FAILED，可带回执地址与备注；失败必填原因。
- `POST /publish-items/{id}/retry`：只允许 FAILED → 回到 PENDING 等下次执行。
- `POST /publish-items/{id}/skip`：PENDING/FAILED → SKIPPED，计划随之结算。
- `GET /publish-records?projectId=&status=&contentType=`：联表返回计划名、稿件标题与版本、账号与渠道、时点、状态、尝试次数、最后回执与错误。

### 管理端

- 新增「发布记录」页（图文记录／视频记录两个入口，按内容类型过滤）：状态筛选、尝试次数、回执链接，操作含尝试抽屉、回执、重试、跳过。
- 回执弹窗：结果、回执地址、备注；失败时备注必填。
- 菜单：发布记录下的两个占位改为「图文记录 / 视频记录」，与「图文与视频发布」里的「图文发布 / 视频发布」区分命名，避免两个同名入口。

### 验证

- `mvn -f backend/pom.xml test`：**107 项通过**（新增单元 2：替身通道成功与缺标题失败；新增集成 4：自动执行完成计划、人工回执、失败重试与跳过、自动项拒绝人工回执）。
- 真实 Worker E2E：建 SERVER_ON_DUE + IMMEDIATE 计划 → 预览 1 条 → 确认 → Worker 2 秒内认领执行 → 记录 `SUCCEEDED`、凭证 `stub-xxxx`、回执链接、计划 `COMPLETED`；人工计划回执后同样置成功。
- 前端 build 通过；无头浏览器：记录页 5 条、尝试抽屉显示「1 成功 stub-0734162d」、人工回执保存成功（「回执已登记」）且行变成功；零运行时错误。
- 截图：`.local/publish-records.png`、`.local/publish-attempts.png`。

### 修掉的缺陷

- `DbCleaner` 未清理 `publish_attempt`，导致既有集成测试删 `publish_item` 时外键报错（17 个用例连锁失败）。
- 人工回执没有递增 `attempts`，页面显示 0 次尝试；改为写 attempt 时同步次数，并补断言。
- 测试里原本删账号来制造失败，被 `publish_item` 外键挡住；改为清空稿件标题让替身通道返回失败。

### 遗留

- 额度在确认时已占用，**失败或跳过不会退回**；额度退回策略要等与商业口径一起定。
- 真实平台对接、平台原生定时、终端执行都还没有实现，当前只有替身通道与人工交付。
- 执行在数据库事务内调用通道，真实 HTTP 投递应移出事务并加退避重试；当前只有手动重试。
- 发布记录没有导出与统计（播放/点赞/评论）字段。


## 2026-12-01 · 计划预览与确认（V9，S2 主体）

把计划草稿接到执行前的最后一步：**预览**展开候选并标出冲突，**确认**在一个事务里落发布项、占当日额度并冻结计划版本。

### 数据（V9）

- `publish_preview`：计划版本、时区、候选与冲突快照、状态（READY／CONFIRMED）、过期时间（30 分钟）。
- `publish_item`：引用稿件版本（`draft_revision_id` + `draft_version`）与账号，存 UTC 时点 + 计划时区本地字面值；`(plan_id, channel_account_id, scheduled_at)` 唯一。

### 展开规则

- 按计划时区解释本地时点：`IMMEDIATE` 取现在（截到分钟）、`SINGLE` 用字面时间、`RECURRING` 支持每日时点或「起止时间 + 间隔」；单个计划最多 200 个时点，展开后候选上限 500。
- 稿件按**账号轮转**分配，同一计划内**不复用**；不足则候选标 `NO_DRAFT`。
- 冲突码：`ACCOUNT_UNAVAILABLE`（归档/授权失效）、`PUBLISH_DISABLED`、`SLOT_TAKEN`（该计划此时点已有发布项）、`NO_DRAFT`、`MEDIA_UNAVAILABLE`、`QUOTA_INSUFFICIENT`（按账号 + 租户时区日期累计比较当日上限）。

### 确认语义

- 预览必须 READY 且未过期（否则 409 `PREVIEW_EXPIRED`）；计划版本必须与预览一致（否则 409 `PREVIEW_STALE`）；计划必须是 DRAFT。
- 事务内**重新校验**每个候选：账号仍启用、稿件仍是 APPROVED 且 `approved_revision` 等于候选版本、额度未超；只落仍可用的候选，全部不可用则 400。
- 额度用 `SELECT ... FOR UPDATE` 锁账号额度桶，跨日先重置再累加；不足直接 409 `PUBLISH_QUOTA_INSUFFICIENT`。
- 成功后：预览置 `CONFIRMED`、计划置 `SCHEDULED`（此后不可再编辑），发布项为 `PENDING`。
- 幂等：`Idempotency-Key` 重放返回首次结果；重复确认同一预览返回 409。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/publish-plans/{id}/preview` | 生成预览（可带 `planRevision` 校验版本） |
| GET | `/publish-previews/{id}` | 读取预览快照 |
| POST | `/publish-previews/{id}/confirm` | 确认并生成发布项（支持 Idempotency-Key） |
| GET | `/publish-items?projectId=&status=` | 发布项列表 |

### 管理端

- 发布计划列表的草稿行新增「预览」：弹窗展示候选（计划时点、账号、稿件版本、冲突原因），顶部汇总候选数与冲突数，按冲突码聚合标签；底部「确认排期」在全部候选冲突时禁用。
- 确认成功后提示「已确认 N 条发布项（跳过 M 条冲突）」，计划状态变为「待执行」。

### 验证

- `mvn -f backend/pom.xml test`：**101 项通过**（新增单元 6：展开规则与上限；新增集成 6：完整预览确认、发布开关关闭、额度封顶、计划改版使预览失效、幂等重放、无已审稿件）。
- 接口 E2E：建计划 v1 → 预览 2 条候选（两篇已审稿件，互不复用）→ 确认 2 条发布项、计划 `SCHEDULED`、额度 `2/8`、重复确认 409。
- 前端 build 通过；无头浏览器以运营身份预览并确认成功（提示「已确认 2 条发布项」），计划行变为待执行；零运行时错误。
- 截图：`.local/plan-preview.png`、`.local/plan-confirmed.png`。

### 修掉的缺陷

- **`Timestamp.valueOf("yyyy-MM-dd HH:mm")` 抛异常**：候选本地时间只到分钟，落库时直接 500。改为仓储层携带 `LocalDateTime`，只在响应里格式化字符串。
- 预览接口对「天数 × 时点」的用例断言写错（用 2 天却按 2 条候选断言），顺手修正测试数据。

### 遗留

- 发布项还没有执行器：到点执行、人工交付回执、失败重试与发布记录页是下一步。
- 预览未校验「每条配图数」（imagesPerPost）与稿件图片数是否匹配，也未做素材复用策略的差异展开。
- 计划确认后不能再改，也不支持暂停/取消/追加批次；需要新批次时另建计划。


## 2026-12-01 · 稿件与审核（V8，S2 第一步）

S2 主线开工：先做组稿与审核，让发布计划有"可引用的冻结稿件"。稿件每次保存生成不可变版本，审核绑定具体版本与内容摘要。

### 数据（V8）

- `content_draft`：标题、当前版本、已通过版本、状态（DRAFT／IN_REVIEW／APPROVED／REJECTED／ARCHIVED）。
- `content_revision`：版本快照（标题、话题、描述、图片序列、推广区域、`content_hash`），`(draft_id, version_no)` 唯一。
- `content_review`：结论、理由、审批人与时间，外键指向版本。

### 状态机与权限

- 创建 → `DRAFT(v1)`；编辑 → 新版本 + 回到 `DRAFT`；提交 → `IN_REVIEW`；审核通过 → `APPROVED` 且 `approved_revision` 固定；退回 → `REJECTED`（**必须写理由**）可再次提交；归档 → `ARCHIVED`。
- 审核通过后再修改：产生新版本并回到 `DRAFT`，`approved_revision` 保留旧版本——已确认排期引用旧版本不受影响。
- 权限分离：运营可编辑与提交，**不能自审**（403「仅项目审核与发布人员可审核稿件」）；审核需项目 REVIEWER 或租户管理员。
- 只能审核当前版本（版本不符 409）；图片必须是同项目且 `READY` 的素材，否则 400。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/content-drafts?projectId=&status=` | 稿件列表（含版本与审核） |
| POST | `/content-drafts` | 新建稿件（同时生成 v1） |
| GET | `/content-drafts/{id}` | 详情（全部版本与审核记录） |
| POST | `/content-drafts/{id}/revisions` | 保存为新版本 |
| POST | `/content-drafts/{id}/submit` | 提交审核 |
| POST | `/content-drafts/{id}/archive` | 归档 |
| POST | `/content-revisions/{id}/review` | 审核结论（APPROVED／REJECTED + 理由） |

### 管理端

- 新增「稿件与审核」页：状态筛选；新建/编辑弹窗（标题、话题、描述、从已入库素材多选图片、推广区域）；提交审核；审核弹窗（通过/退回 + 理由）；版本抽屉逐版展示标题、话题、图片数、区域、内容摘要与审核意见。
- `canReview` 按项目角色计算：管理员恒可审，运营即使有编辑权也看不到审核按钮。
- 菜单位置：按设计文档新增独立入口「稿件与审核」，放在素材库与矩阵账号之间（原站没有独立稿件页，这一点在复刻差异中已注明）。

### 验证

- `mvn -f backend/pom.xml test`：**89 项通过**（新增单元 5、集成 4：完整生命周期、退回与重提、素材可用性与跨项目、审核人不能编辑）。
- 接口 E2E：建稿 201(v1) → 新版本 v2 → 提交 `IN_REVIEW` → 运营自审 403 → 审核人退回（理由入库）→ 重新提交 → 通过 `APPROVED/approvedRevision=2` → 再编辑回 `DRAFT(v3)` 且 `approvedRevision` 仍为 2。
- 前端 build 通过；无头浏览器以 `reviewer1` 审核一条待审稿件成功（提示「已通过审核」，行状态变为已通过），版本抽屉显示 3 个版本；零运行时错误。
- 截图：`.local/content-drafts.png`、`.local/content-versions.png`。

### 修掉的缺陷

- **三元表达式自动拆箱 NPE**：`Integer approved = "APPROVED".equals(d) ? revision.versionNo() : draft.approvedRevision();` 在退回路径上把 `null` 拆箱，直接 500。改为显式 `Integer.valueOf(...)`，并补上退回用例覆盖该分支。

### 遗留

- 稿件还没和发布计划联动：S2 下一步做预览（按计划时区展开候选、标出冲突/额度/账号不可用/素材不足）与确认（幂等 + 额度占用 + 发布项）。
- 审核辅助提示（品牌名/城市/主题一致性、绝对化用语）未做。
- 稿件不能复制或删除，只支持归档；版本对比视图未做。


## 2026-12-01 · 矩阵账号与当日额度（V7）

按菜单顺序把「矩阵账号」从占位换成真实功能：账号登记、授权状态、发布开关、每日额度与账号分组，为 S2 的预览与确认准备候选账号。

### 数据（V7）

- `channel_account`：渠道、归一账号标识、显示名、主页、来源（人工／官方）、授权状态、发布开关、每日上限、状态；`(tenant, channel, identifier)` 唯一。
- `account_group` + `account_group_member`：同项目名称唯一，`version` 用于成员变更的乐观并发。
- `quota_bucket`：按账号每日计量，记录 `quota_date` 与租户时区，读取时惰性重置。

### 规则

- **标识归一**：去空白、转小写；`https://www.douyin.com/user/abc/` 与 `www.douyin.com/user/abc` 视为同一账号，避免重复登记。
- **授权与开关独立**：`auth_status` 与 `publish_enabled` 分开；撤销授权只置 `REVOKED` 并关开关，历史发布项不受影响；对已撤销账号重新开启发布返回 400。
- **额度**：每日上限 1～1000，按租户时区换日；上限修改同步到额度桶；`used` 在发布项落地后由认领与确认写入，当前读数为 0。
- **分组**：成员更新必须提交当前 `version`，过期返回 409 `ACCOUNT_GROUP_VERSION_STALE`；成员必须属于同项目账号。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/channel-accounts?projectId=&channel=&authStatus=&status=&groupId=` | 账号列表与过滤 |
| POST | `/channel-accounts/manual` | 人工登记发布目标（自动建额度桶） |
| PATCH | `/channel-accounts/{id}` | 改显示名／主页／上限／开关／授权状态／归档 |
| POST | `/channel-accounts/{id}/revoke` | 撤销授权并关闭发布 |
| GET | `/channel-accounts/{id}/quota` | 当日额度（跨日自动重置） |
| GET/POST | `/account-groups` | 分组列表与创建 |
| PUT | `/account-groups/{id}/members` | 成员全量替换（带版本校验） |

### 管理端

- 新增「矩阵账号」页：渠道／授权筛选，账号列表显示渠道与标识、授权标签、发布开关（行内切换）、每日上限、所属分组；操作含额度弹窗、编辑、撤销。
- 登记／编辑弹窗：渠道、账号标识（登记后锁定）、显示名、主页、每日上限；编辑时补授权状态与发布开关。
- 分组管理弹窗：新建分组、查看成员数与版本、按多选维护成员（版本冲突自动刷新并提示）。
- 菜单同步：矩阵账号从 P1 占位改为真实入口。

### 验证

- `mvn -f backend/pom.xml test`：**80 项通过**（新增单元 5、集成 4：登记与重复、开关与撤销、列表过滤与跨项目、分组版本控制）。
- 接口 E2E：登记 201（标识归一为 `www.douyin.com/user/geo-abc`）、重复 409、额度 `12/0/12`、关开关 200、撤销后 `REVOKED+off`、对已撤销账号开开关 400、分组 v1→v2、旧版本 409、按分组过滤 2 条。
- 前端 `npm run build` 通过；无头浏览器：列表正确、弹窗登记成功（提示「账号已登记」）、额度弹窗显示 `每日上限 8 · 已用 0 · 剩余 8`、分组弹窗显示 `主力账号 v2`；无运行时错误。
- 截图：`.local/channel-accounts.png`、`.local/channel-groups.png`。

### 遗留

- 官方授权（OAuth）流程尚未实现，当前只有人工登记；`source` 字段已为后续预留。
- 额度 `used` 还没有写入方：等 S2 发布项认领／确认时按日界累加。
- 账号不能删除，只支持归档；分组在计划预览中的解析随 S2 一起做。


## 2026-12-01 · AI 一键创作、文本资源与算粒（V6）

按菜单顺序推进到创作主链路：**估算 → 预占 → Worker 生成 → 入库 → 结算/退回**，四类子任务独立推进，产物落到文本资源池与素材库。模型用可替换端口 + 本地确定性替身，生产换真实模型不改业务代码。

### 数据（V6）

- `resource_group`（同项目同类型名称唯一）、`text_resource`（标题／话题／关键词／描述，AI 与手工共用）。
- `media_asset` 增列 `creation_job_id`、`output_no` 与唯一键：AI 图片与文本一样按 (job, 序号) 唯一。
- `grain_wallet`（可用／冻结）、`grain_ledger`（业务键 + 动作唯一，追加写）。
- `creation_request`（冻结知识库版本、业务词、区域、各类数量与价格估算）、`creation_job`（四类子任务，状态与结算）。

### 生成端口

- `TextModel` / `ImageModel` 两个端口；`StubTextModel` 依据知识库与业务词确定性拼装（同序号结果稳定，便于补跑与测试），`StubImageModel` 用 JDK ImageIO 按规格生成真实 PNG。
- 通过 `geo.model.text-provider` / `image-provider` 切换实现，默认 `stub`。

### 执行与账务

- `CreationWorker` 只在 worker profile 启用，`@Scheduled` 轮询；认领用 `SELECT ... FOR UPDATE SKIP LOCKED`，多 Worker 不抢同一项。
- 生成与对象上传在事务外；入库、分项结算、退回与状态推进放在 `CreationPersistence` 的同一事务里。
- 补跑只处理缺失序号：先查已有 `output_no`，只生成缺的部分，已入库的不重复入库也不重复扣费。
- 账务动作：`RESERVE`（可用→冻结）、`SETTLE`（冻结消耗）、`RELEASE`（冻结→可用）、`GRANT`（演示充值）；业务键 + 动作唯一，天然幂等。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/creation-requests/quote` | 估算：返回分项与合计、当前可用/冻结 |
| POST | `/creation-requests` | 提交：校验知识库归属与状态，预占算粒，建四类子任务 |
| GET | `/creation-requests?projectId=&status=` | 请求列表（含子任务） |
| GET | `/creation-requests/{id}` | 请求详情 |
| POST | `/creation-jobs/{id}/retry` | 补跑失败子任务（重新预占并排队） |
| GET/POST | `/text-resources`、`PATCH /text-resources/{id}` | 文本资源列表、手工录入、归档 |
| GET/POST | `/resource-groups` | 资源分组 |
| GET | `/grain-wallet`、`/grain-wallet/ledger` | 钱包与流水 |
| POST | `/grain-wallet/grant` | 演示充值（仅租户管理员） |

### 管理端

- **AI 一键创作**：知识库选择、品牌用名、业务词、全国/同城、四类数量、描述长度、图片规格；实时估算；提交后列表显示每个子任务的进度与结算。
- **创作历史**：按状态筛选，详情抽屉展示子任务次数、失败原因与补跑入口。
- **算粒明细**：可用/冻结卡片、开发用充值（管理员）、流水分页表格（动作、金额、余额、业务键）。
- **标题／关键词／描述**：三个菜单入口共用文本资源页，按 `kind` 区分；支持来源筛选、手工录入、归档。
- 菜单同步：AI 一键创作、标题／关键词／描述、创作历史、算粒明细 从占位改为真实页面；AI 图片创作、矩阵账号、发布记录等仍为占位。

### 验证

- `mvn -f backend/pom.xml test`：**71 项通过**（新增单元 4：估算与数量上限、替身文本模型确定性、替身图片规格；新增集成 3：完整链路、余额不足、跨项目知识库）。
- 真实 Worker E2E（本机 API + worker 两个进程 + MySQL + S3）：提交 3 标题/2 话题/1 描述/2 图片 → 全部 SUCCEEDED，估算与结算均 27 算粒；文本资源 3/2/1 条；AI 图片 2 张 READY（约 108KB/118KB PNG）；钱包 300 → 273，冻结归零；流水 `GRANT → RESERVE → SETTLE×4`。
- 前端 `npm run build` 通过；无头浏览器：估算随数量变化（34 → 2）、提交成功提示「已提交，预占 2 算粒」、列表出现待处理请求、创作历史/算粒/文本资源页数据正确；无运行时错误。
- 截图：`.local/ai-creation.png`、`.local/creation-history.png`、`.local/grain.png`、`.local/text-resources.png`。

### 取舍与遗留

- 提示词版本**尚未随请求冻结**：当前替身模型不使用提示词，`creation_request` 已预留字段，接真实模型前补上选择与冻结。
- 输出分组未开放选择，AI 产物自动归入 `AI-{请求短号}` 分组；分组管理界面在资源页可见但暂不能新建（接口已可用）。
- 关键词不在四类创作里（设计只定义标题／话题／描述／图片），关键词由 GEO/SEO 页面手工或后续 AI 批量生成。
- 图片预览缺下载接口：素材库只显示元数据，S2 组稿前补短期签名下载。
- 开发用充值接口仅管理员可用，接入商业充值前只作演示。


## 2026-12-01 · 企业知识库与提示词管理（S1 创作基础）

按复原后的菜单顺序推进，把「企业知识库」和「提示词管理」两个入口从占位页换成真实功能，对应计划里 S1 的 BE-2 工作项。

### 数据

- V5 迁移：`knowledge_base` / `knowledge_version`、`prompt_template` / `prompt_version`。
- 默认库唯一用**生成列 + 唯一索引**在库层兜底：`default_slot = CASE WHEN is_default = 1 THEN project_id END`，避免并发下出现两个默认库。
- 系统模板随迁移写入 5 条（标题／话题／描述／图片／上下文，各带 `{{变量}}`），`scope='SYSTEM'` 只读。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/projects/{projectId}/knowledge-bases` | 项目内知识库列表（含当前版本快照） |
| POST | `/projects/{projectId}/knowledge-bases` | 新建（名称唯一，可设为默认库） |
| GET | `/knowledge-bases/{id}` | 详情（当前版本） |
| POST | `/knowledge-bases/{id}/versions` | 追加版本：未传字段保留原值，传空串表示清空 |
| GET | `/knowledge-bases/{id}/versions` | 版本历史 |
| PATCH | `/knowledge-bases/{id}` | 设为默认 / 归档 |
| GET | `/prompt-templates?projectId=&type=&channel=` | 系统模板 + 项目模板 |
| POST | `/prompt-templates` | 新建项目模板（名称同项目唯一） |
| POST | `/prompt-templates/{id}/versions` | 追加版本（系统模板返回 403，提示先复制） |
| POST | `/prompt-templates/{id}/copy` | 复制为项目模板（系统或项目模板均可作源） |
| GET | `/prompt-templates/{id}/versions` | 版本历史 |
| PATCH | `/prompt-templates/{id}` | 归档 |

### 规则与权限

- 知识库：名称 1～128，全称 255、主营 512、长文本 8000 上限；版本合并语义为「null 保留、空串清空」；项目内默认库唯一；跨项目与非成员统一 404。
- 提示词：类型 TITLE/TOPIC/DESCRIPTION/IMAGE/CONTEXT，渠道 ALL/DOUYIN/XIAOHONGSHU/VIDEO_ACCOUNT；正文 1～8000；变量名需字母开头、最长 32、去重后最多 30 个；系统模板任何写操作 403。
- 权限：列表随项目可见性；创建、追加版本、复制、归档都需要项目 OPERATOR 或租户管理员。

### 管理端

- 新增「企业知识库」页：列表显示默认库标记与当前版本，创建/编辑弹窗覆盖九个字段，保存即新版本，版本历史弹窗，一键设为默认。
- 新增「提示词管理」页：类型筛选；系统/项目标签区分；「查看」抽屉展示正文、变量与版本历史；系统模板可「复制到项目」；项目模板可「新版本」「归档」。
- 菜单同步：企业知识库、提示词管理改为真实入口（不再显示 P1 角标）；智能体中心仍为 P3 占位。

### 验证

- `mvn -f backend/pom.xml test`：**64 项通过**（新增单元 5、集成 5）。集成用例覆盖：保存即新版本且历史不被覆盖、默认库唯一、重名 409、跨项目 404、系统模板只读 403、复制后归属项目、项目模板版本递增。
- 接口 E2E：建库 201(v1) → 追加版本 200(v2) → 版本 2 条 → 重名 409 → 第二默认库把原默认清掉；系统模板改正文 403 → 复制 201 → 建项目模板 201 → 新版本 v2；列表 7 条（系统 5 + 项目 2）。
- 前端 `npm run build` 通过；无头浏览器：知识库页显示默认库与 v2、版本弹窗正常；提示词页 7 行、点「复制到项目」后 8 行并提示成功；无运行时错误。
- 截图：`.local/knowledge-page.png`、`.local/prompts-page.png`（已 gitignore）。

### 遗留

- 知识库尚未接入 AI 一键创作（该模块仍是 P1 占位）。
- 提示词没有做「按渠道自动匹配」的下拉，生成任务落地时再补。
- 归档知识库/模板的筛选 UI 未加（接口已支持 status）。


## 2026-12-01 · 按复刻方案复原菜单目录

以《[功能盘点与复刻方案](./GEO智推矩阵复刻方案.md)》第 7～24 行的模块清单为基线，把侧栏从扁平 5 项改回原站的分层目录：**14 个一级入口、11 个二级页面**，未实现的模块保留入口并标注规划批次，点击进入该模块的范围说明页。

### 复原后的目录

| 原站模块 | 菜单入口 | 当前状态 |
| --- | --- | --- |
| 工作台 | 工作台 | 已实现（/workbench） |
| 企业知识库 | 企业知识库 | P1 规划占位 |
| 提示词与智能体 | 提示词管理 / 智能体中心 | P1 / P3 规划占位 |
| AI 一键创作 | AI 一键创作 | P1 规划占位 |
| AI 图片与制图 | AI 图片创作 / 智能制图 / 模板制图 | P1 / P3 / P3 规划占位 |
| GEO/SEO 优化 | 标题 / 关键词 / 描述 | P1 规划占位 |
| 素材库 | 素材库 | 已实现（/media） |
| 矩阵账号 | 矩阵账号 | P1 规划占位 |
| 图文与视频发布 | 图文发布 / 视频发布 | 已实现（同一发布计划页，按入口预设内容类型） |
| 智能矩阵排期 | 图文排期 / 视频排期 | 已实现（同一页面，按入口预设为周期排期） |
| 发布记录 | 图文记录 / 视频记录 | P1 / P2 规划占位 |
| 创作历史与算粒 | 创作历史 / 算粒明细 | P1 规划占位 |
| 私信与视频混剪 | 私信聚合 / 自动回复 / 快速成片 | P3 规划占位 |
| 平台管理（本系统补充） | 客户项目 / 成员管理 | 已实现；成员管理仅管理员可见 |

### 实现方式

- [layout/menu.ts](../frontend/src/layout/menu.ts)：单一数据源，定义菜单树、规划批次与范围说明；已实现入口直接指向现有路由，未实现入口生成 `/roadmap/{slug}`。
- [AppSidebar.vue](../frontend/src/layout/components/AppSidebar.vue)：改为 `el-sub-menu` 二级渲染，按角色过滤（`adminOnly`）；高亮不依赖 `default-active` 的响应式行为，改为按 `router.resolve(leaf.to).fullPath === route.fullPath` 自行判定（同一页面多个入口也能精确高亮），并在路由变化时自动展开所属分组。
- [RoadmapView.vue](../frontend/src/views/RoadmapView.vue)：规划占位页，标题取路由 meta，正文展示所属模块、实现范围（摘自设计文档与复刻方案）与下一步；路由按 slug 批量生成，标签页名称随模块变化。
- 发布入口口径：`/plans?contentType=IMAGE_POST|VIDEO&mode=publish|schedule`。发布计划页读取查询串，在页头显示「入口：图文发布」，新建草稿时预设内容类型与排期方式（发布→单次定时，排期→周期）。
- 侧栏样式：一级 46px、二级 40px 缩进，选中项主色填充；规划条目右侧显示 P1/P2/P3 角标（绿/黄/灰），折叠态下自动隐藏。

### 验证

- `npm run build`（vue-tsc + vite）通过，业务 chunk 62KB（gzip 21.8KB）。
- headless Chrome 复核：一级 14 项、二级叶子 26 项与方案一致；点「企业知识库」进入 `/roadmap/knowledge`，标题、批次、3 条范围与下一步正常，标签页显示模块名；点「图文发布」进入 `/plans?contentType=IMAGE_POST&mode=publish`，页头入口提示、菜单高亮「图文发布」、新建弹窗默认「图文 + 单次定时」；运营账号看不到「成员管理」，访问 `/members` 仍被重定向；无运行时错误。
- 截图：`.local/menu-tree.png`、`.local/menu-roadmap.png`（已 gitignore）。

### 已知取舍

- 四个发布/排期入口共用一个页面，标签页按路径去重，因此同一页面只会保留一个标签（首个入口的名称）；菜单高亮与页头提示仍能区分当前入口。
- 规划占位页只做说明，不提供假操作按钮，避免误以为功能已上线。


## 2026-12-01 · S3 兼容对象存储与媒体入库（S1 媒体工作项）

### 本地 S3 的选择

GitHub release 直链在当前网络被拦（连接中断/410），Docker 又不可用。改用 **Maven Central 上的 s3proxy 4.3.0**（Java 直跑、filesystem 后端、S3 API 兼容），监听 `127.0.0.1:19000`，数据落在 `D:\Work\iTence\GEO-matrix-local\s3\data`。新增 [dev-s3.ps1](../scripts/dev-s3.ps1)（start / stop / status / config），与 [dev-mysql.ps1](../scripts/dev-mysql.ps1) 同一套路。

- 关键验证：MinIO Java 客户端的 SigV4 **预签名 PUT 能被 s3proxy 接受**，直传链路（浏览器/脚本 → 对象存储）可用。
- 应用侧新增 `S3MediaStorage`（预签名、stat、put、delete）与 `MediaBucketInitializer`（启动幂等建桶，`geo.storage.ensure-bucket` 可关）。就绪探针的 `objectStorage` 由 `OUT_OF_SERVICE` 变为 **UP**。

### 数据与接口

- V4 迁移：`media_group`（同项目名称唯一）、`media_asset`（`PENDING`/`READY`/`ARCHIVED`，`object_key` 唯一，带租户/项目/分组外键，列表索引 `(tenant, project, status, created_at)`）。
- 接口：`POST /media-assets/uploads`（登记 + 签名地址）、`POST /media-assets/uploads/{id}/complete`（校验大小、实际类型与摘要）、`POST /media-assets/{id}/content`（API 中转上传，绕开桶跨域）、`GET /media-assets`、`PATCH /media-assets/{id}`（归组/归档）、`GET|POST /media-groups`。
- 校验（`MediaValidation`，纯函数）：类型白名单 jpeg/png/webp/mp4/quicktime（**拒收 SVG**，可带脚本）、扩展名必须与声明类型一致、图片 15MB / 视频 200MB 上限、文件名禁止路径分隔符、对象键 `projects/{projectId}/media/{assetId}/{safeName}` 并清洗非安全字符。
- 权限：列表随项目可见性；上传、归组、归档限租户管理员或项目 OPERATOR。
- 审计：`media.upload.created`、`media.asset.ready`、`media.asset.updated`、`media.asset.archived`、`media.group.created`。

### 管理端

- 新增「素材库」页（菜单 + 路由 + 标签页）：分组筛选、状态筛选、上传、归组、归档，列表显示类型/大小/来源与时间。
- 上传策略：先向 API 取签名地址直传；直传失败（当前桶未配 CORS 时必然失败）自动回退到 `/media-assets/{id}/content` 经 API 中转，两条路径共用同一入库校验。
- 工程优化：`vite` 增加 `manualChunks`（vue / element-plus / icons 独立成块），业务代码 chunk 从 1.08MB 降到 **53KB（gzip 17.9KB）**，依赖块可长缓存。
- 若依式增强补齐：标签页右键菜单（刷新页面 / 关闭当前 / 关闭其他 / 全部关闭）+ `keep-alive` 缓存，关闭标签即释放缓存，刷新通过移出再放回 include 触发重挂载。

### 验证

| 项 | 结果 |
| --- | --- |
| `mvn -f backend/pom.xml test`（GEO_TEST_DB_* + GEO_S3_*） | **54 项通过**（单元 33：密码 2、令牌 3、指纹 4、访问守卫 4、计划规则 14、媒体规则 6；集成 21：幂等 9、计划 8、媒体 4） |
| 就绪探针 | `db` UP、`objectStorage` UP，整体 200 |
| 媒体 E2E（curl 脚本） | 建组 201 → 取签名 201 → 预签名直传 200 → 完成校验 READY（70B、MD5 `2cd8bde4…`）→ 列表 1 条 → 归组+归档 200；SVG 400、超限 400 |
| 前端 | `npm run build` 通过；无头 Chrome 选择本地 PNG 上传，出现「可用」行与成功提示，无运行时错误 |
| 截图 | `.local/media-page.png`（已 gitignore） |

### 踩坑与修正

- V4 之后测试清库顺序要变：先 `media_asset`、`media_group` 再清项目，否则外键阻塞（已修 `PublishPlanDraftIntegrationTest`）。
- 对象不存在曾按「存储不可用 503」返回，语义不对：改为 `VALIDATION_FAILED`（对象尚未上传），并补用例。
- `scripts/dev-*.ps1` 的端口探测改用 `TcpClient`（`Test-NetConnection` 在端口关闭时要等数秒，循环探测会把脚本拖到超时）。

### 遗留

- 预览图与压缩版本尚未生成（需要图像处理库），当前只保存原图与规格。
- 素材列表未分页（数据量小时可接受，P1 试点前补游标分页）。
- 桶未配 CORS：浏览器上传走 API 中转；如需直传，给桶加允许来源 `http://127.0.0.1:5173`。
- 视频时长/尺寸校验待渠道规格确认后补。


## 2026-12-01 · 管理端排版对齐若依（主题配色不变）

按若依（RuoYi-Vue）的经典后台骨架重排管理端：**左侧菜单 + 顶部导航 + 标签页 + 内容区**。配色与品牌标识沿用原主题（深绿侧栏 `#183e38`、主色 `#236951`、浅灰底 `#f4f6f5`、白色卡片），只调整结构、间距与导航形态。

### 结构调整

| 区域 | 改造前 | 改造后（若依式） |
| --- | --- | --- |
| 导航 | 顶部横向导航，居中 992px 内容 | 左侧固定侧栏（210px，可折叠到 64px），深绿底、选中项主色高亮、底部显示当前身份与角色 |
| 顶栏 | 品牌 + 导航 + 项目下拉 + 用户 | 折叠按钮 + 面包屑（首页 / 当前页），右侧项目切换与头像下拉（用户名、角色、当前项目、退出） |
| 标签页 | 无 | 访问过的页面形成可关闭标签，首页固定，关闭当前页自动跳到相邻标签；左侧菜单高亮与标签联动 |
| 内容区 | 固定宽度居中 | 全宽自适应，页面标题 + 操作按钮右对齐，卡片式面板；移动端侧栏转为抽屉（遮罩点击关闭） |
| 登录页 | 独立页头 | 保持独立，无侧栏与标签 |

### 实现

- 新增布局组件：`frontend/src/layout/AppLayout.vue`、`components/AppSidebar.vue`、`AppNavbar.vue`、`AppTags.vue`、`AppMain.vue`，菜单配置在 `layout/menu.ts`（管理员专属项带 `adminOnly`）。
- 新增 `stores/layout.ts`：侧栏折叠状态（localStorage 持久化）、移动端抽屉、标签集合；登出与 401 统一清空标签。
- `App.vue` 按 `meta.public` 分流：登录页单独渲染，其余进入布局；内容区带若依式的 `fade-transform` 过渡。
- 菜单改用 `el-menu`（`router` 模式、`collapse` 折叠、折叠时图标自动出 tooltip），主题色通过 `--el-menu-*` 变量注入，不写死内联色。
- 默认项目选择改为：本人参与的进行中项目 → 最早已建的进行中项目，避免管理员登录后停在无关的新项目。

### 验证

- `npm run build`（vue-tsc + vite）通过。
- headless Chrome（CDP）复核：侧栏 4 项（管理员）/ 3 项（运营，成员管理隐藏）；折叠后宽度 64px 且标题隐藏；标签由「工作台」累积到「工作台 / 客户项目 / 成员管理 / 发布计划」；面包屑「首页 / 发布计划」；面包屑与菜单高亮随路由切换；移动端（820px）侧栏抽屉与遮罩正常；页面无运行时错误。
- 截图：`.local/layout-workbench.png`、`.local/layout-collapsed.png`、`.local/layout-plans.png`、`.local/layout-mobile.png`（本地验证产物，已 gitignore）。

### 遗留

- 标签页未实现若依的右键菜单（刷新、关闭其他、关闭左右）；后续按需要补。
- 内容区未做 keep-alive 缓存，切换标签会重新请求接口（当前数据量小，可接受）。


## 2026-12-01 · 本机 MySQL 实测、计划草稿与登录/项目页（S1 收尾）

本轮先解决"能不能真正跑起来"：本机 MySQL 8.0.35 的 root 密码不可得，且项目铁律是不使用 Docker。做法是用本机 MySQL 二进制在**纯 ASCII 路径**下起一份独立实例（`127.0.0.1:3307`，数据目录 `D:\Work\iTence\GEO-matrix-local\mysql`），与系统既有的 3306 实例互不影响，新增 `scripts/dev-mysql.ps1` 管理 init/start/stop/status。

> 踩坑记录：mysqld 用 ANSI argv 解析路径。首轮把数据目录放在含中文的项目路径下，`--datadir` 被截断成 `D:\Work\iTence\GEO\`，启动直接失败。数据目录必须是纯 ASCII。

### 数据库与测试实测

- 建库 `geo_matrix`、`geo_matrix_test`（utf8mb4 / utf8mb4_0900_ai_ci），建项目账号 `geo_matrix`（mysql_native_password，避免 caching_sha2 在无 TLS 时需 `allowPublicKeyRetrieval`）。
- Flyway V1/V2/V3 在真实 MySQL 8.0.35 上依次执行成功（API 启动日志与 `flyway_schema_history` 可查），至此"迁移待实测"的遗留项关闭。
- 后端 44 项测试全部通过：单元 27（密码散列 2、令牌 3、请求指纹 4、项目访问守卫 4、计划草稿规则 14），集成 17（幂等与审计 9、计划草稿 8）。集成测试经 `GEO_TEST_DB_URL/USER/PASSWORD` 直连本机测试库，未配置时自动跳过——不需要 Docker。

### 本轮修掉的缺陷

| 问题 | 触发方式 | 处理 |
| --- | --- | --- |
| 幂等集成用例恒失败 | `business-error` 端点不计数，"错误响应重放"却断言控制器只执行一次 | 端点改为先计数再抛错，重放仍为 1，断言才真正成立 |
| 建项目 500 | 携带 `Idempotency-Key` 创建无成员项目，审计明细读 `members.size()` 空指针 | 改为空安全计数；补集成回归用例 `projectWithoutMembersCanBeCreated` |
| 计划时区过宽 | `ZoneId.of` 接受 `UTC+8`、`+08:00` 等偏移量 | 改为只接受具名 IANA 时区（跨夏令时必须按地区解释本地时点） |
| 计划越权可读 | `GET /publish-plans/{id}` 只校验租户，非项目成员能读到别家客户的计划 | 可见性跟随所属项目，统一 404 `RESOURCE_NOT_ACCESSIBLE` |

### 计划草稿（S1 最后一项后端工作）

- V3 迁移：`publish_plan`（用途、内容类型、执行方式、时区、状态、`revision`、排期与选择 JSON）+ `publish_plan_version`（`(plan_id, revision)` 唯一的不可变快照）。[迁移](../backend/src/main/resources/db/migration/V3__publish_plan_draft.sql)
- 接口：`POST /publish-plans`、`PATCH /publish-plans/{id}`、`GET /publish-plans`、`GET /publish-plans/{id}`、`GET /publish-plans/{id}/versions`。[控制器](../backend/src/main/java/cn/itence/geo/publishing/PublishPlanController.java)
- 规则校验（纯函数，便于单测）：立即/单次/周期三态；周期必须"每日时点"或"起止加间隔"二选一；时点 `9:00` 归一为 `09:00`、排序去重、重复即报错；跨度 ≤366 天且窗口不短于间隔；配图数默认 4（1–18）；试发至多一个账号；视频计划不接受配图数。[规则](../backend/src/main/java/cn/itence/geo/publishing/PlanValidation.java)
- 权限：草稿维护限租户管理员或该项目 OPERATOR；REVIEWER 只读；非成员与跨租户 404。
- 并发：`UPDATE ... WHERE revision = ?` 条件更新，冲突返回 409 `PLAN_REVISION_STALE` 并附当前版本；每次成功修改追加版本快照并写审计 `plan.created` / `plan.updated`。

### 管理端（登录、项目切换与 A01 前端）

- 登录与首次初始化（bootstrap）、会话恢复（localStorage + `/auth/me`）、路由守卫、401 统一登出。
- 顶部项目切换；客户项目页（新建/编辑/成员分工）；成员管理页（仅管理员，导航按角色隐藏）；发布计划页（草稿列表、向导式创建/编辑表单、版本历史弹窗）。
- 默认项目：优先"本人参与且进行中"的项目，其次进行中项目，避免刷新后停在无关或已归档项目。
- 验证：`npm run build`（vue-tsc + vite）通过；headless Chrome 经 CDP 走通 管理员登录 → 切换项目 → 计划列表 → 版本弹窗 → 退出 → 运营登录。A01 前端结果：运营只看到「客户甲」，访问 `/members` 被重定向到工作台，页面无运行时错误。冒烟脚本整理为 `scripts/ui-smoke.mjs`（需要已启动的 dev server 与带 CDP 的 Chrome，未纳入 CI）。截图见 `.local/shot-plans.png`、`.local/shot-projects.png`（本地验证产物，已 gitignore）。

### 验证状态

| 项 | 结果 |
| --- | --- |
| `mvn -f backend/pom.xml test`（GEO_TEST_DB_* 指向本机测试库） | 44 项通过 |
| Flyway V1–V3 | 在 MySQL 8.0.35 上成功执行 |
| 登录/成员/项目/隔离 E2E（curl 脚本） | bootstrap 201、重复 bootstrap 409、跨项目 404、非管理员建项目 403、匿名 401、错误口令 401 |
| 计划接口 E2E | 建草稿 201(rev1) → 改 200(rev2) → 过期提交 409 → 版本列表 2 条；坏时区/坏时点 400；试发多账号 400 |
| 幂等 | 同键同请求返回同一计划 id；同键异内容 409 |
| 前端 | 类型检查与生产构建通过；无头浏览器全流程通过 |
| 就绪探针 | `db` UP；`objectStorage` OUT_OF_SERVICE（未配置 S3，整体 503，符合既定行为） |

### 遗留

- 对象存储仍未配置：素材上传与压缩版本需要一套 S3 兼容存储（可接已有服务，非 Docker 路线），属 S1 媒体工作项前置。
- 预览、确认、额度与发布项（S2）：计划当前只到草稿，`publish_preview`/`publish_item` 尚未建表。
- Element Plus 全量引入，生产包 1.08 MB（gzip 356 KB）；后续按需引入或 `manualChunks` 拆分。
- git 仓库、分支策略与 CI 仍未建立（ST-03 收尾项）。
- 独立 MySQL 实例以 root 空密码起步，仅限本机开发；接入共享环境时需改口令并收敛权限。

## 2026-12-01 · 登录身份与客户项目隔离（S1 第二排工作项）

按既定决策，本项目不使用 Docker：移除 Testcontainers 依赖，集成测试保留本机库直连模式（`GEO_TEST_DB_*`，未配置时自动跳过）。本轮交付租户、成员、客户项目、项目成员与登录身份。

### 交付内容

- V2 迁移基线：`tenant`、`tenant_member`（BCrypt 密码散列，用户名全局唯一）、`client_project`（归档保留历史）、`project_member`（项目分工 OPERATOR/REVIEWER）、`auth_session`（不透明令牌仅存 SHA-256），均带外键约束。[迁移脚本](../backend/src/main/resources/db/migration/V2__tenant_project_and_session.sql)
- 登录身份：`POST /api/v1/auth/bootstrap` 初始化首个租户与管理员（仅租户表为空时允许，重复调用返回 409）；`POST /api/v1/auth/login` 返回 Bearer 令牌（默认 12 小时，`geo.auth.token-ttl`），统一文案不区分账号不存在与密码错误；`GET /api/v1/auth/me` 返回当前身份。幂等键的租户/操作者维度随登录自动生效（`AuthenticatedOperatorContextResolver` 替换匿名解析器）。
- 成员与项目接口：`POST/GET /api/v1/tenants/{tenantId}/members`（仅租户管理员）；`GET/POST /api/v1/projects`、`GET/PATCH /api/v1/projects/{id}`、`PUT /api/v1/projects/{id}/members`（创建与管理仅管理员，成员校验同租户归属，同名项目返回 409）。
- 访问隔离（A01 语义）：跨租户与非成员访问项目统一返回 404 `RESOURCE_NOT_ACCESSIBLE`，不泄露存在性；管理动作身份不符返回 403 `PERMISSION_DENIED`；未登录统一 401 `UNAUTHENTICATED`。决策函数抽取为纯函数并有单元测试。[守卫](../backend/src/main/java/cn/itence/geo/project/ProjectAccessGuard.java)
- 审计留痕接入业务：租户初始化、成员创建、项目创建/更新/归档/成员变更均写 `audit_log`。
- 幂等过滤器对身份解析失败（基础设施故障）改按统一错误体响应，避免容器错误页。

### 验证状态

- Maven 打包通过；单元测试 13 项通过（指纹 4、令牌 3、密码散列 2、访问守卫 4）。
- 幂等/审计集成测试 9 项待实测：需先建测试库并设置 `GEO_TEST_DB_URL`/`GEO_TEST_DB_USER`/`GEO_TEST_DB_PASSWORD` 后执行 `mvn -f backend/pom.xml test`。
- 无数据库冒烟（`GEO_DB_MIGRATE=false`）：liveness 200；未登录访问 `/projects` 返回 401 `UNAUTHENTICATED`（无令牌不触库）；携带令牌访问与登录在数据库不可用时返回 500 统一错误体；参数校验返回 400 `VALIDATION_FAILED` 并列出字段；`/v3/api-docs` 已收录全部 7 个新端点；Swagger UI 正常。
- V2 迁移 SQL 与登录全链路待连接真实 MySQL 后实测。

### 遗留

- 同上轮：API/Worker 项目账号 JDBC 连接与迁移执行待实测；幂等/审计集成测试待本机测试库凭据补跑。
- 计划草稿数据模型（`publish_plan` 草稿与版本）属同一 S1 工作项，尚未开始，为下一步。

## 2026-12-01 · S1 后端骨架基础设施（迁移、幂等、审计、统一错误与 OpenAPI）

对应 S1 后端骨架工作项的待交付部分：数据库迁移、OpenAPI、统一错误码、`Idempotency-Key` 处理与审计日志。

### 交付内容

- 依赖新增：Flyway（`flyway-core` + `flyway-mysql`）、springdoc-openapi 2.8.6、`spring-boot-starter-validation`、`spring-boot-starter-test` 与 Testcontainers 1.21.3（MySQL 容器用于集成测试）。
- 数据库迁移：V1 基线创建 `idempotency_record` 与 `audit_log`（[迁移脚本](../backend/src/main/resources/db/migration/V1__idempotency_and_audit.sql)）。API 与 Worker 启动时默认执行迁移；数据库不可用时进程启动失败，可用 `GEO_DB_MIGRATE=false` 跳过迁移用于诊断（就绪探针仍按各组件状态返回 503）。
- 统一错误码：`ErrorBody`（code/message/hint）+ `ErrorCode` + `BusinessException` + 全局异常处理；未知路径与跨资源访问统一返回 `RESOURCE_NOT_ACCESSIBLE`，未预期异常只进日志。[实现位置](../backend/src/main/java/cn/itence/geo/common/error/GlobalExceptionHandler.java)
- 幂等处理：`/api/v1/**` 的 POST/PUT/PATCH 携带 `Idempotency-Key` 时启用。同键同请求重放原结果（含错误响应）；同键不同内容 409 `IDEMPOTENCY_KEY_CONFLICT`；并发同键 409 `IDEMPOTENCY_IN_PROGRESS`；IN_PROGRESS 超时（默认 600 秒，`geo.idempotency.in-progress-timeout-seconds`）可由同请求接管。租户与操作者维度已进唯一键，登录落地后由 `OperatorContextResolver` 实现填充。[过滤器](../backend/src/main/java/cn/itence/geo/common/idempotency/IdempotencyFilter.java)
- 审计日志：`AuditRecorder` 写入 `audit_log`（租户、操作者、动作、实体、请求 ID、detail JSON），独立于业务事务，写入失败仅记日志不阻断业务。[记录器](../backend/src/main/java/cn/itence/geo/common/audit/AuditRecorder.java)
- OpenAPI：`/v3/api-docs` 与 `/swagger-ui.html`，业务控制器随后续模块开发自动收录。CORS 过滤器改为显式注册并置于最高优先级，保证幂等过滤器直接写出的重放与 409 响应也带跨域头。

### 验证状态

- Maven 打包通过；`RequestFingerprintTest` 4 项单元测试通过。
- 10 项幂等与审计集成测试（真实 MySQL 8.0.35）已就绪：Docker 可用时经 Testcontainers 执行；或设置 `GEO_TEST_DB_URL`/`GEO_TEST_DB_USER`/`GEO_TEST_DB_PASSWORD` 指向已建测试库直连本机执行。本机 Docker 未运行且未提供本机凭据，本轮自动跳过，**待实测**。
- 无数据库冒烟（`GEO_DB_MIGRATE=false`，随机端口启动 API）：liveness 200；readiness 503（`db` DOWN、`objectStorage` OUT_OF_SERVICE，与既定行为一致）；`/v3/api-docs` 200 返回文档元信息；`/swagger-ui.html` 302 至 UI；CORS 预检对允许来源 200、未列名来源 403；携带 `Idempotency-Key` 的 POST 在数据库不可用时返回 500 统一错误体且带跨域头。
- 冒烟中发现并修复：统一错误体 `message` 为 null 时未回落默认文案，已在 `ErrorBody.of` 统一处理。

### 遗留

- API/Worker 使用项目账号的 JDBC 连接与启动迁移仍待实测（需配置 `GEO_DB_USER`/`GEO_DB_PASSWORD`，账号需对 `geo_matrix` 具建表权限）。
- 幂等与审计集成测试待补跑（Docker 启动后 `mvn -f backend/pom.xml test`，或提供本机测试库凭据后以 `GEO_TEST_DB_*` 运行）。

## 2026-12-01 · 前端独立配置与部署

- 管理端从开发、生产配置读取 `VITE_API_BASE_URL`。开发默认直连本机 API，生产可在构建时指定完整 API 地址，或使用同域反向代理。[开发配置](../frontend/.env.development) · [生产配置](../frontend/.env.production)

## 2026-12-02 · 发布执行保障与交付补全（S3 执行器收口、S4 交付）

### 数据（V13）

- `publish_item` 增租约与发送许可：`lease_owner`、`lease_epoch`、`lease_expires_at`、`external_business_key`、`dispatched_at`、`published_at`、`retry_after`。
- `publish_attempt` 增 `event_id`、`channel`、`lease_epoch`，唯一键 `(item_id, event_id)`；`finished_at` 允许为空以承载租约阶段。
- 新增 `publish_evidence`（发布回执与搜索截图分开存放，含关键词、渠道、地区、采集时间、来源、截图对象键）与 `channel_event`（渠道事件按稳定标识去重）。

### 执行保障

- **原子认领**：`claimDue` 用 `FOR UPDATE OF i SKIP LOCKED` 锁发布项，写租约代数、过期时间并落一条 `LEASED` 尝试；多 Worker 不抢同一项。
- **发送许可**：`beginDispatch` 在短事务内原子写 `DISPATCHING`、`external_business_key` 与 `dispatched_at`；投递在事务外执行，结果归并再入短事务，第三方调用不占事务。
- **三态回执**：`DELIVERED / REJECTED / UNKNOWN`。明确拒绝按重试上限进入 `RETRY_WAIT`（退避后重新排队）或 `FAILED`；结果未知转 `UNKNOWN` 待确认，不自动重发。
- **事件去重**：回执与回调按 `event_id` 唯一，重复或乱序回执只落一次；`reportSuccess` 更新本次租约尝试而非重复插入。
- **恢复扫描**：Worker 定时释放无发送许可的过期租约、把超时未归的 `DISPATCHING` 转 `UNKNOWN`、到点 `RETRY_WAIT` 重新排队。
- **对账**：`UNKNOWN` 项由审核人员核对平台作品后核为已发布或明确未发布，附理由与凭证，不直接重发。
- **额度退回**：明确失败、跳过、取消时释放对应额度占用；`FAILED` 项不再占用时段。
- **实际发布时间**：将平台回传或人工核验的时间写入 `published_at`，交付 CSV 与回执确认时间分列，缺失时留空。

### 交付与审核辅助

- 凭证接口：`POST /publish-items/{id}/evidence`（multipart，可带截图）登记搜索/回执凭证，`GET` 列表、`DELETE` 删除；发布记录页展示凭证数并弹窗管理。
- 批量人工回执：`POST /publish-items/batch-receipt` 同一事务内对多条人工项应用同一结果。
- 对账入口：`POST /publish-items/{id}/reconcile`，待确认项核为已发布或明确未发布。
- 审核辅助：`GET /content-drafts/{id}/review-hints`，按企业知识库检查品牌用名、城市主题一致性、绝对化用语与证书案例来源，只提示不替代审核。

### 验证

- `mvn -f backend/pom.xml test` 覆盖执行保障集成 6 项（模拟成功的发布时间、未知结果对账与去重、过期租约释放重认领、超时转待确认、凭证上传与下载、批量回执）与审核辅助集成 2 项。
- 前端 `npm run build`（vue-tsc + vite）通过，发布记录页接入凭证/批量回执/对账，稿件页接入审核提示。
- 遗留：真实渠道适配、平台原生定时与终端执行仍未接入，当前仍由替身与人工交付承载。

## 2026-12-02 · 运行监控、恢复演练与渠道申请材料

### 数据（V14）

- `grain_ledger` 增自增序号 `seq`，恢复演练按流水顺序复核算粒余额，避免依赖创建时间排序。

### 运行可见性

- 新增 `GET /api/v1/monitoring?projectId=`：可执行队列积压与最老延迟、发布项状态分布、阻塞与待确认数量、渠道回调事件（总数/已归并/待归并）、创作任务失败率、账号可用数与算粒可用/冻结、恢复累计（租约释放、超时转待确认、等待重试）。
- 指标口径：队列积压只统计非人工模式且计划处于执行状态、已到点的待执行与等待重试项；最老延迟取这些项中最早的计划时点与当前时间的差。

### 恢复演练与事件重放

- `POST /api/v1/monitoring/recovery/drill` 执行一轮完整恢复：释放无发送许可的过期租约、把超时未归的 `DISPATCHING` 转 `UNKNOWN`、到点的 `RETRY_WAIT` 重新排队、重放未归并的渠道事件、把尝试次数对齐到实际最大尝试序号，返回各项处理数量与剩余事件数。
- `GET /api/v1/monitoring/recovery/verify` 核验算粒总账（按 `seq` 顺序重放 GRANT/RESERVE/SETTLE/RELEASE 复核可用与冻结，与钱包比对）、已确认作品数、尝试次数与最大尝试序号一致性，不修改数据。
- Worker 恢复轮次同时触发事件重放，单批 100 条，失败事件保留待下一轮。

### 渠道回调

- `POST /api/v1/webhooks/channels/{channel}` 要求配置 `GEO_CHANNEL_WEBHOOK_SECRET` 并验证 `X-Signature`（SHA-256(secret + 原始报文)）。事件按稳定标识去重后入库，归并时用 `businessKey` 匹配发送许可。

### 渠道申请材料

- 新增 [渠道能力表](./渠道能力表.md)：抖音、小红书、视频号逐能力填写，当前全部待验证，附填写口径与结论汇总。
- 新增 [开放平台申请](./开放平台申请.md)：抖音优先的申请清单、主体材料、权限优先级、回调配置、测试账号要求、验证步骤与决策门影响。

### 验证

- `mvn -f backend/pom.xml test`：**129 项通过**（原 127 + 监控与恢复演练集成 2 项：监控指标、恢复演练处理租约/超时/重试并重放回调、核验算粒总账）。
- 前端构建未受影响，未改动前端代码。
- 遗留：监控告警阈值尚未按真实试点数据设定，先以接口与看板可见为主；渠道能力表的验证列待申请与实测回填。

## 2026-12-02 · 渠道适配层与官方授权链路

### 数据（V15）

- `channel_account` 增 `auth_token_ref`（令牌加密引用，不存明文）、`auth_expires_at`、`auth_provider`。
- 新增 `channel_authorization`：一次性 state、时效、状态（PENDING/COMPLETED/EXPIRED/REVOKED）与完成时间，`(tenant_id, state)` 唯一。

### 渠道适配接口

- 新增 [ChannelAdapter](../backend/src/main/java/cn/itence/geo/channel/ChannelAdapter.java)：统一 `authorize`、`exchangeCode`、`validateContent`、`submit`、`queryResult`、`parseWebhook`、`cancel`，按平台与账号类型确定可用能力。
- [StubChannelAdapter](../backend/src/main/java/cn/itence/geo/channel/StubChannelAdapter.java)：本地确定性替身，支持 `__reject` / `__unknown` 故障注入，默认启用。
- [DouyinChannelAdapter](../backend/src/main/java/cn/itence/geo/channel/DouyinChannelAdapter.java)：抖音适配骨架，凭据未配置或能力未验证时返回明确错误，不静默降级。
- [ChannelAdapterRegistry](../backend/src/main/java/cn/itence/geo/channel/ChannelAdapterRegistry.java)：按渠道选择适配实现；只有显式声明通配（channel 返回 `*`）的本地替身才兜底，真实适配未覆盖的渠道直接失败，避免真实渠道被静默交给替身并返回假回执。注册替身时打印一次告警。
- [ChannelTokenCipher](../backend/src/main/java/cn/itence/geo/channel/ChannelTokenCipher.java)：AES-256-GCM 加密渠道令牌，密钥由 `geo.channel.token-secret` 经 SHA-256 派生（不截断、不补零）；密钥未配置时返回配置错误，不再被 catch 包装成内部错误。
- [ChannelCredentialService](../backend/src/main/java/cn/itence/geo/channel/ChannelCredentialService.java)：提交侧读取账号的令牌加密引用并解密，令牌缺失或过期时传空，由适配实现决定是否拒绝（抖音缺令牌直接拒绝提交）。

### 官方授权

- [ChannelAuthorizationService](../backend/src/main/java/cn/itence/geo/channel/ChannelAuthorizationService.java)：发起授权（一次性 state、10 分钟时效、校验 projectId 与账号归属、已授权账号拒绝重复发起）→ 提交授权码换取令牌（校验 state、事务内行锁）→ 令牌加密落库、账号置为已授权并标记 OAUTH 来源；撤销时清除令牌、关发布开关并作废仍待完成的授权会话。发起与完成统一要求计划编辑权限。
- 接口：`POST /channel-authorizations`、`POST /channel-authorizations/{id}/complete`（须回带 `state`）；`POST /channel-accounts/{id}/revoke` 改为经授权服务，同步清除令牌。

### 执行接入

- [ChannelPublishGateway](../backend/src/main/java/cn/itence/geo/publishing/ChannelPublishGateway.java)：`geo.publish.provider=channel`（环境变量 `GEO_PUBLISH_PROVIDER`）时通过适配接口先校验内容再提交，令牌经 `ChannelCredentialService` 解密后随提交传入；与本地替身网关并存按配置切换。

### 管理端

- 矩阵账号页新增「发起授权」入口与授权弹窗（授权地址 + 授权码，状态随会话回带），授权列展示 `authProvider` 与到期时间；入口按是否已持有令牌判断，撤销后可再次发起。

### 验证

- 单元：`mvn -f backend/pom.xml test` 报告 148 项、跳过 68 项，即 **80 项单元测试通过**（新增适配层 7 项、令牌加密 5 项）。
- 集成：**68 项**授权与发布集成测试需 `GEO_TEST_DB_*` 指向的 MySQL，本机未配置时自动跳过；授权链路 6 项覆盖令牌加密往返、state 不匹配拒绝、过期拒绝、撤销清理待完成会话与撤销后重新授权。
- 前端 `npx vue-tsc --noEmit` 通过。

### 评审修复（同日）

- 通配替身：`StubChannelAdapter` 的 `channel()` 改为通配 `*`，注册表先精确匹配再回落，未配置真实适配的渠道明确失败；`geo.publish.provider` 支持 `GEO_PUBLISH_PROVIDER` 覆盖，否则渠道网关无法启用。
- 令牌闭环：`ChannelAdapter.SubmitRequest` 增 `accessToken`，发布网关经 `ChannelCredentialService` 解密注入；令牌缺失或过期时抖音适配拒绝提交，过期只记告警不再带病发送。
- 加密：SHA-256 派生 AES-256 密钥，替换原先零填充或截断到 16 字节的密钥派生；密钥未配置返回配置错误而非内部错误；解密前校验 base64 与长度。
- 授权会话：完成时校验一次性 state（常量时间比较）、事务内 `FOR UPDATE` 行锁加状态更新计数，杜绝重复完成；撤销作废待完成会话；`complete` 与 `start` 统一要求计划编辑权限；`projectId` 校验账号归属。
- 清理：删除重复的 `ChannelService.revoke`、未被调用的 `accountTokenRef`、`accountAuthExpiresAt`、`findByState`，以及测试里未使用的 `postRaw` 与 `tenantId`；`redirect_uri` 由 `GEO_CHANNEL_REDIRECT_URI` 真实填充。
- 遗留：抖音适配仍为骨架，真实提交/查询/回调需平台凭据与测试账号验证后接入；平台原生定时与终端执行仍未接入。

## 2026-12-03 · P2 矩阵扩展：平台原生定时、视频去重与需人工介入通知

### 数据（V16）

- `publish_item` 增 `platform_plan_id`：平台原生排期计划标识，提交成功后写入，非原生定时为空。

### 平台原生定时（PLATFORM_NATIVE）

- `PlanValidation.requireExecutionMode` 与预览确认放开 `PLATFORM_NATIVE`。
- `PreviewRepository.claimNativeDue`：在提前提交窗口（`geo.publish.native-window-minutes`，默认 1440 分钟）内原子认领 `PENDING` 的原生定时项并写租约。
- `PublishExecutionService.submitNativeBatch`：短事务发放发送许可 → 事务外经适配接口提交（携带计划时点）→ 事务内保存 `platformPlanId` 并置 `SUBMITTED`，结果三态归并。
- `PublishExecutionService.queryNativeResults`：周期性查询 `SUBMITTED` 项，平台确认后写入实际发布时间并置 `SUCCEEDED`。
- `PublishExecutor` 的执行轮次同时触发原生提交与查询。

### 视频去重

- 预览的稿件分配按 `mediaReuse` 去重：`NO_REUSE_IN_PLAN` 计划内不复用、`REUSE_WITHIN_ACCOUNT` 账号内不复用、`REUSE_ALLOWED` 允许复用；不足时标 `NO_DRAFT`。

### 需人工介入通知

- `GET /api/v1/monitoring/needs-attention?projectId=` 按待确认、待人工处理、异常三类返回数量与最近条目，供工作台优先提示。

### 验证

- `mvn -f backend/pom.xml test`：**150 项通过**（新增原生定时与视频去重集成 2 项）。
- 前端 `npm run build`（vue-tsc + vite）通过，计划页启用平台原生定时选项。
- 遗留：原生定时的真实提交与查询仍由替身承载，待平台凭据与提交窗口实测后接入真实适配；终端执行仍未接入。

## 2026-12-03 · P2 收尾：批量对账、批量重试与通知汇总

### 批量操作

- `PublishExecutionService.batchReconcile`：对多条待确认项逐条核对，同一事务内串行处理，任一失败整体回滚。
- `PublishExecutionService.batchRetry`：对多条失败或等待重试项重新排队，逐条复核额度。
- 接口：`POST /publish-items/batch-reconcile`、`POST /publish-items/batch-retry`；发布记录页新增批量对账与批量重试入口。

### 通知汇总

- `MonitoringQuery.notifications`：合并发布侧需人工介入项（待确认、待人工处理、异常）与账号授权到期提醒，`authWarningDays` 控制到期预警窗口。
- 接口：`GET /monitoring/notifications?projectId=`；工作台新增「需人工介入」面板。

### 验证

- `mvn -f backend/pom.xml test`：共 154 项（单元 80 项执行；74 项集成需 `GEO_TEST_DB_*`，未配置时跳过）。
- 前端 `npm run typecheck`（vue-tsc）通过，发布记录页接入批量对账/重试，工作台接入通知面板。
- 遗留：终端执行与 P3 增强仍未开发。

## 2026-12-04 · P2 修复：原生定时链路、去重轮转与通知口径

### 平台原生定时

- 提交令牌：原生链路改为按账号解密访问令牌后提交，与 `ChannelPublishGateway` 一致；缺失时由适配器拒绝，不再无条件传空。
- 内容校验：提交前调用 `validateContent`，不合规直接记拒绝，不再等平台拒。
- 结果查询：`ResultQuery` 独立为四态（`DELIVERED`、`PENDING`、`REJECTED`、`UNKNOWN`）并携带平台发布时间；`PENDING` 只延后重查，不改写发布项状态。
- 查询口径：只查计划时点已到的项，同一项按 `last_query_at` 退避（默认 180 秒）；单条查询异常不再中断同批，失败记录次数与原因；超过计划时点 24 小时仍无结果转待确认。
- 平台标识：`queryResult` 改传 `platform_plan_id`（缺失时回落发布项 ID），成功后回写平台作品 ID；`platformPlanId` 不再是只写不读的字段。
- 错窗回退：认领不再要求 `scheduled_at > now`，计划时点已过的项按立即提交处理，避免 Worker 停机或重试退避跨过窗口后永久滞留。
- 停止计划：恢复任务扫描"计划已停止但仍已提交"的原生项，按适配器取消能力撤销；撤销失败或渠道不支持时在发布项留痕。
- 事务纪律：认领、结果归并各自成 `TransactionTemplate` 事务，归并前锁计划行；`claimNativeDue` 的 `FOR UPDATE ... SKIP LOCKED` 在实际事务中生效。
- 参数：`GEO_PUBLISH_NATIVE_QUERY_INTERVAL_SECONDS`（默认 180）、`GEO_PUBLISH_NATIVE_QUERY_TIMEOUT_HOURS`（默认 24）；租约 TTL 改用 `GEO_PUBLISH_LEASE_TTL_SECONDS`。
- 数据（V17）：`publish_item` 增 `last_query_at`；按状态扫描复用既有 `idx_item_due`，不重复建同构索引。

### 视频去重与批量操作

- 复用策略：`REUSE_ALLOWED` 恢复按发布位轮转（此前游标未推进，全部位都压在第一条稿件）；`NO_REUSE_IN_PLAN` 与 `REUSE_WITHIN_ACCOUNT` 语义不变。
- 批量接口：`batch-reconcile` 与 `batch-retry` 限制单次 100 条并按键去重，重复 ID 不再导致整批回滚；前端批量重试加防重提交。
- 批量对账：补"发布时间"字段并透传，避免 `SUCCEEDED` 项 `published_at` 为空。

### 通知与监控

- 账号授权提醒：已撤销（`REVOKED`）与已失效（`EXPIRED`/`PENDING` 等）一律返回，生效中的授权只在到期日落入预警窗口时返回。
- 计数口径：三类需介入项改为一次聚合取计数，减少按桶重复扫描。
- 跳转口径：通知面板为项目全量口径，跳转不再附带工作台日期，避免"卡片显示 N 条、列表 0 条"。
- 刷新时机：切换项目才刷新通知，改日期只刷新工作台汇总。

### 文档

- README 修正未闭合反引号、重复的通知与监控条目、测试口径（154 项，跳过 74/16 两种场景分别说明），补两个原生查询配置项。

### 验证

- 临时 MySQL 8.0.35（独立 data 目录与 3308 端口，用完即删）：`mvn -o test` 报告 `Tests run: 154, Failures: 0, Errors: 0, Skipped: 16`，含新增的原生定时 3 项与批量/通知 3 项。
- 无数据库环境：`Tests run: 154, Skipped: 74`，执行的 80 项全过。
- 前端 `npm run typecheck` 通过。

## 2026-12-07 · P2 终端执行（配对、认领与回传）

### 数据（V18）

- 新增 `executor_pair_code`：配对码摘要、账号范围（JSON）、时效与消费时间；明文只在签发响应里返回一次。
- 新增 `executor_device`：设备名称、平台、最近上报版本、状态、凭据摘要（SHA-256）、心跳与撤销时间。
- 新增 `executor_account_grant`：设备与账号唯一授权，撤销后保留记录用于追溯。
- `publish_item` 增 `executor_device_id`：记录认领设备，服务端认领为空。

### 配对与设备身份

- `POST /api/v1/executors/pair-codes`（项目计划维护权限）签发 `XXXX-XXXX` 配对码，默认 15 分钟有效、一次使用，摘要入库，账号范围必须是本项目账号。
- `POST /api/v1/executors/pair` 用配对码换设备凭据（32 字节随机数，只返回一次），同一事务内消费配对码并写入设备与授权范围；第二次使用返回 409 `EXECUTOR_PAIR_CODE_INVALID`。
- 设备只认 `X-Executor-Token`，与操作者会话完全分离；凭据无效或设备已撤销统一 401 `EXECUTOR_UNAUTHENTICATED`。
- `POST /api/v1/executors/heartbeat` 上报版本与在线状态，返回 `minVersion` 与 `upgradeRequired`；心跳超过 `geo.executor.offline-seconds` 判为离线。
- `GET /api/v1/executors?projectId=` 列出设备、在线状态与授权范围；`PUT /api/v1/executors/{id}/grants` 调整范围立即生效；`POST /api/v1/executors/{id}/revoke` 撤销设备并作废全部授权。

### 计划与认领

- 预览确认放开 `TERMINAL`：确认后计划停在 `READY`（其余模式仍为 `SCHEDULED`），页面显示“等待终端启动”。
- `POST /api/v1/publish-plans/{id}/start` 携带 `deviceId`：校验终端模式、待启动状态、设备在线、版本可用以及授权范围覆盖计划内全部账号，`READY→ACTIVE` 并记录审计；重复启动直接返回当前状态，不新增发布项。
- 暂停接受 `READY`；终端计划从暂停恢复回到 `READY`，需要在线终端再次启动。
- `ExecutorRepository.claimTerminal` 按设备授权范围过滤，使用 `FOR UPDATE OF i SKIP LOCKED` 原子认领，写租约代数、到期时间、尝试与 `executor_device_id`，返回尝试 ID；两台终端并发认领同一项只有一个能拿到。
- `POST /api/v1/publish-attempts/{attemptId}/begin` 复用 `beginDispatch` 写发送许可与 `geo-{item}-{epoch}` 业务键；计划暂停、停止或租约失效时拒绝发放。

### 回传与恢复

- `POST /api/v1/publish-attempts/{attemptId}/report` 支持 `DELIVERED`／`REJECTED`／`UNKNOWN`／`BLOCKED`；事件标识缺省为“业务键 + 尝试 ID”，重复回传返回 `duplicate=true`，状态只落一次。
- 新增 `BLOCKED`：设备上报平台要求身份验证等原因时置阻塞、保留额度占用并清租约；持有人处理后可用 `POST /publish-items/{id}/retry` 重新排队（重试与跳过都接受 `BLOCKED`）。
- 设备发出后失联：租约到期由恢复扫描把 `DISPATCHING` 转 `UNKNOWN`，该项不再被重新认领；旧租约回传返回 409，不回写状态。
- 停止计划时一并取消 `BLOCKED` 项，避免残留无法继续的阻塞项。

### 管理端

- 新增“执行终端”页：设备列表（在线／离线／已撤销、版本、心跳、最近错误）、签发配对码（可复制）、授权范围编辑、撤销设备。
- 发布计划页启用终端模式；`READY` 计划显示“等待终端启动”与“启动”入口，启动弹窗只列出本项目设备并标注在线状态与版本。

### 验证

- `mvn -o test`（本机 MySQL 8.0.35，`127.0.0.1:3307`）：`Tests run: 164, Failures: 0, Errors: 0, Skipped: 16`（跳过项依赖 S3 与视频工具）；Flyway V17→V18 迁移无警告。
- 无数据库环境：`Tests run: 164, Skipped: 80`，执行的 84 项全过。
- 新增单元 4 项：配对码字母表与归一化、凭据摘要稳定性、版本比较（含缺段、后缀与空值）。
- 新增集成 6 项：配对→启动→认领→发送许可→回传且重复回传去重、双设备不重复认领同一项、撤销与离线拒绝、低版本拒绝、断线转待确认后人工对账、阻塞回传与显式重试后重新认领。
- 前端 `npm run typecheck` 与 `npm run build` 通过。
- 遗留：真实终端客户端、设备侧安全存储与凭据轮换尚未接入；真实平台提交仍由渠道适配骨架承载。
