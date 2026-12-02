# UnifiedPush 支持

> 状态：**已实现（管理端，站内通知）**  
> 目标：服务器侧发生变化时，主动推送到 Android 应用；**不依赖 Google FCM**，可自建分发通道。

## 实现摘要

- 依赖：`org.unifiedpush.android:connector:3.3.6`；用户安装 ntfy / NextPush 等分发器。
- 注册：`PushManager.enable()` → 分发器返回 endpoint → `SparkPushService.onNewEndpoint()`。
- 服务端：复用网站已有的出站 Webhook（`/api/v2/me/hooks`，`direction=out`、`format=json`），把
  endpoint 作为 `target_url` 保存；通知发布时 `Notice::dispatchOut()` 直接 POST 原文。
- 接收：分发器把原始 body 交给 `SparkPushService.onMessage()`，`PushPayload` 解析
  `{event, notice}` 信封（兼容 ntfy 的 `{title,message}` 与纯文本），按通知 id 去重后弹本地通知。
- 关闭：`UnifiedPush.unregister()` + 删除对应 Webhook。

### 需要的网站改动（已随本次提交）

1. `/api/v2/me/hooks*` 的 `requireLogin()` 改为 `Auth::meIdentity()`，允许个人令牌（Bearer）——
   手机端没有浏览器会话，设备码登录只拿到 `spark_…` 令牌。
2. 修复 `Notice::outboundRequest()` 收到 `find()` 的**语言映射**（数组）时 cast 成 `"Array"` 的问题；
   JSON 信封额外附带 `titleI18n` / `bodyI18n`，客户端按自身语言选择。
3. 文档（`ApiDoc.php`）注明 hooks 支持 Bearer。

### 限制

- 网站当前只有「站内通知」会走出站 Webhook；内容/论坛/状态事件还需要在对应保存点调用
  `Notice::dispatchOut()` 或新增事件分发器，本次未做。
- 出站 Hook 按**精确目标**匹配：广播通知只发给管理员创建的广播 Hook，个人 Hook 只收到
  发给该账号的定向通知。因此普通成员的手机暂时收不到广播通知；要做广播推送需要在
  服务端增加批量分发（队列/分批），而不是把广播直接扇出给所有个人 Hook。
- 出站 Webhook 只允许公网地址（`urlIsPublic`），自建 ntfy 必须能从服务器访问。
- ntfy 作为分发器时，ntfy 自身也会显示该 topic 的消息；可在 ntfy 里将该订阅静音。
- UnifiedPush 只转发 body，不转发 `X-Spark-Signature`，因此 App 不做 HMAC 校验，安全性依赖
  endpoint（能力 URL，保存在加密偏好中）。

---


## 0. 范围

**第一阶段（管理应用 `org.sparkorg.sparkmanage`）**

- 内容变更：新闻 / 联系人 / 开放平台内容的发布、更新、删除，首页精选变化
- 论坛变更：新讨论、新回复、待处理举报
- 状态变更：节点离线 / 恢复
- 实例变更：`services.json` 里的服务地址更新

**后续（主应用 `org.sparkorg.sparkorg`）**

- 复用同一套协议与传输层，按用户订阅「新闻更新 / 论坛回复」。

**不在本阶段**

- 即时聊天式推送；推送只用于提醒，不承载正文数据
- 动态加载插件；推送消息只带类型与少量标识，详情由 App 重新请求

---

## 1. 为什么用 UnifiedPush

| 方案 | 依赖 | 后台耗电 | 自建 |
| --- | --- | --- | --- |
| FCM | Google Play 服务 | 低 | 否 |
| UnifiedPush | 用户安装分发器（ntfy / NextPush 等） | 低（分发器持有连接） | 是 |
| App 自建 WebSocket | 无 | 高，且系统会杀后台 | 是 |
| WorkManager 定时轮询 | 无 | 中，最短 15 分钟 | 是 |

本项目面向「可自建、无 GMS」的场景，选 UnifiedPush：

- App 不常驻、不持有长连接；
- 分发器（distributor）负责与推送服务器保持连接；
- 推送服务器可以自建（例如 ntfy），也可以让用户自选。

---

## 2. 总体架构

```text
        ┌──────────────┐   1. 注册，拿 endpoint   ┌──────────────────┐
        │  Android App │ ───────────────────────▶ │ UnifiedPush 分发器 │
        │  (connector) │ ◀─────────────────────── │  ntfy / NextPush  │
        └──────┬───────┘   2. onNewEndpoint       └────────┬─────────┘
               │                                             │
               │ 3. 上报 endpoint + topics + 权限             │ 5. 投递
               ▼                                             │
        ┌──────────────┐   4. 事件发生 → POST endpoint       │
        │  业务服务器   │ ────────────────────────────────────┘
        │ 主站/论坛/状态│
        └──────────────┘
```

关键点：

- **endpoint 是能力 URL**，本身就是凭据，按密钥对待；
- 推送内容不超过 4096 字节（明文 ≤ 3993 字节）；
- 分发器不在线时无法保证送达，**不能作为唯一告警通道**；
- 业务服务器只发「发生了什么」，具体数据由 App 拉取。

---

## 3. 客户端设计（管理应用）

### 3.1 依赖

```kotlin
// gradle/libs.versions.toml
unifiedpush = "3.3.6"   // 2026-11 最新；以构建时可用版本为准

// app/build.gradle.kts
implementation("org.unifiedpush.android:connector:3.3.6")
```

`minSdk 23` 不受影响；不需要提升到 31。

### 3.2 Manifest

```xml
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<service
    android:name=".data.push.SparkPushService"
    android:exported="false">
    <intent-filter>
        <action android:name="org.unifiedpush.android.connector.PUSH_EVENT" />
    </intent-filter>
</service>
```

- 库自带接收分发器广播的 `MessagingReceiver`，业务侧只需实现 `PushService`；
- 不要自己声明 `NEW_ENDPOINT` / `MESSAGE` 等广播接收器；
- Android 13+ 的通知权限在**用户打开推送开关时**再申请，不在启动时弹。

### 3.3 代码结构（计划新增）

| 文件 | 职责 |
| --- | --- |
| `data/push/SparkPushService.kt` | 继承 `PushService`：`onNewEndpoint` / `onMessage` / `onUnregistered` / `onRegistrationFailed` |
| `data/push/PushRepository.kt` | 开关、选择分发器、注册/注销、上报 endpoint、主题订阅 |
| `data/push/PushSubscriptionStore.kt` | 本机保存：是否启用、分发器包名、endpoint、主题、上次同步时间 |
| `data/push/PushPayload.kt` | 消息协议解析、校验、去重 |
| `data/push/PushApi.kt` | 向业务服务器上报订阅 / 注销 / 测试 |
| `ui/push/PushNotifications.kt` | 通知渠道、构造通知、PendingIntent 路由 |
| `ui/settings/PushSettingsFragment.kt` | 设置页「推送通知」：开关、分发器、主题、测试 |

### 3.4 注册与同步流程

```text
用户打开「推送通知」开关
  ├─ Android 13+：申请 POST_NOTIFICATIONS
  ├─ UnifiedPush.getDistributors(context)
  │    ├─ 为空 → 提示安装分发器，开关保持关闭
  │    └─ 有 → tryUseCurrentOrDefaultDistributor / tryPickDistributor
  ├─ UnifiedPush.register(context, instance = "manage", messageForDistributor = "Spark 管理")
  └─ 等待 PushService.onNewEndpoint(endpoint)

onNewEndpoint
  ├─ 保存 endpoint（内存 + 持久化）
  ├─ 若已登录业务账号 → 上报订阅
  └─ 未登录 → 等下次登录后补报

App 每次启动（前置条件：已启用）
  ├─ getAckDistributor 检查分发器是否还在
  ├─ register(...) 让连接状态重新对齐
  └─ 若 endpoint 变化 → 更新服务器记录
```

注销：

- 关闭开关、退出登录、切换业务账号 → `UnifiedPush.unregister(...)` + 通知服务器删除订阅；
- 删除顺序：先删服务器记录，再解除本地注册，避免留下无法清理的 endpoint。

### 3.5 消息处理

`onMessage` 只做三件事：解析、去重、发通知。**不做网络请求**。

- 校验 `v == 1`、`type` 在允许列表内、`ts` 不过期（如 24 小时）；
- 按 `dedupeKey`（事件 ID）去重，保留最近 100 条；
- 通知渠道：`spark_manage_alerts`（「管理提醒」，默认重要性）；
- 通知 ID 用 `type + target` 的稳定哈希，同一目标更新而不是堆叠；
- 点击通知 → `MainActivity`，附带 `push_target`，由首页路由到对应页面；
- 通知文案优先用 App 自己的中英文案（按 `type`），服务端文案仅作兜底；
- 权限被拒 / 渠道被关：不影响注册，下次打开设置时提示。

### 3.6 与其他功能的一致性

- 设置页沿用现有双语资源与 `?attr/colorSurface` 背景；
- 新增页面同样调用 `applyEdgeToEdge(binding.root)`，不引入新的状态栏处理方式；
- 所有请求在后台线程执行，错误映射与现有 `AdminApi` / `ForumApi` 一致。

---

## 4. 消息协议

### 4.1 订阅上报

```http
POST /api/v2/push/subscribe
Authorization: Bearer spark_...
Content-Type: application/json

{
  "endpoint": "https://push.example/up/xxxx",
  "keys": { "p256dh": "…", "auth": "…" },
  "instance": "manage",
  "topics": ["content", "forum", "status", "instance"],
  "app": "manage",
  "versionCode": 1
}
```

```json
{ "subscriptionId": "sub_01H..." }
```

- `keys` 仅在分发器提供 Web Push 公钥时存在（NextPush 等）；
- ntfy 端点不需要 `keys`；
- 同一 endpoint 重复上报按更新处理（幂等）。

### 4.2 注销

```http
POST /api/v2/push/unsubscribe
Authorization: Bearer spark_...

{ "subscriptionId": "sub_01H..." }
```

服务端在收到 `404` / `410`（endpoint 失效）时也要主动删除记录。

### 4.3 推送内容

```json
{
  "v": 1,
  "id": "evt_01H...",
  "type": "forum.reply",
  "ts": 1795000000,
  "data": { "discussionId": "11", "postId": "42" },
  "title": { "zh": "论坛有新回复", "en": "New forum reply" },
  "body": { "zh": "…", "en": "…" }
}
```

- `type` 允许列表：`content.published`、`content.updated`、`content.deleted`、
  `home.news.changed`、`forum.discussion`、`forum.reply`、`forum.report`、
  `status.down`、`status.up`、`instance.changed`、`push.test`；
- `data` 只放 ID / 计数，不放正文、邮箱、令牌；
- `title` / `body` 是可选中英双语兜底，App 优先本地化；
- 超过 4096 字节直接视为无效（服务端发送前裁剪）。

---

## 5. 服务端需求（只写需求，不改 `Service-Newsite`）

> 本节是给 Web / 论坛侧的接口需求，不在本仓库实现。

### 5.1 订阅存储

| 字段 | 说明 |
| --- | --- |
| `subscription_id` | 服务端生成 |
| `endpoint` | 作为密钥存储，日志脱敏 |
| `p256dh` / `auth` | Web Push 加密用，可空 |
| `account` | 所属账号，决定权限与可见事件 |
| `topics` | 订阅的事件类型 |
| `app` / `version_code` | 区分管理应用 / 主应用 |
| `created_at` / `last_seen` | 过期清理 |

### 5.2 事件来源

| 事件 | 触发点 | 收件人 |
| --- | --- | --- |
| `content.*` | v2 保存 / 删除接口成功 | 有对应 `*.edit` 权限的账号 |
| `home.news.changed` | 首页精选增删 / 排序 | 有 `news.edit` 的账号 |
| `forum.*` | Flarum webhook；没有 webhook 扩展则定时拉取 `discussions?sort=-lastPostedAt` | 论坛管理员（按 Flarum 组判定） |
| `status.*` | Komari 监控状态变化 | 状态账号 / 管理员 |
| `instance.changed` | `services.json` 内容变化 | 已订阅的所有管理端 |

论坛事件必须**在论坛侧产生**，或由持有论坛凭据的服务产生；
不得把主站 `spark_...` 令牌发给论坛，也不得把论坛令牌发给主站。

### 5.3 发送

- 普通端点：`POST <endpoint>`，`Content-Type: application/json`，body 为 4.3 的 JSON；
- Web Push 端点：RFC8291 加密 + VAPID（服务端保存 VAPID 私钥，App 上报公钥）；
- 失败重试：指数退避，最多 3 次；
- `404` / `410` → 删除订阅；
- 同一事件按 `subscription + event id` 去重；
- 发送前再次校验收件人权限，避免越权泄露；
- 聚合：短时间多条（如 5 分钟内的回复）合并成一条「N 条新回复」。

### 5.4 测试接口

```text
POST /api/v2/push/test     # 给自己发一条 push.test
```

用于设置页「发送测试通知」，不写业务事件。

---

## 6. 安全与隐私

1. endpoint 是能力 URL：只存服务端、不写日志、不放进通知；
2. 订阅与账号绑定，退出登录 / 切换账号必须注销；
3. 推送内容不含令牌、密码、邮箱、正文；
4. 主站 / 论坛 / 状态令牌继续隔离，推送不改变任何鉴权边界；
5. 远程推送只触发 App 主动拉取，不把推送内容当作可信数据；
6. `endpoint` 变化（分发器切换）时先更新服务器再删除旧记录。

---

## 7. 分阶段计划

| 阶段 | 内容 | 依赖 |
| --- | --- | --- |
| P0 | 本文档 + 协议冻结 | 无 |
| P1 | 客户端注册 / 设置页 / 通知渠道；用 `curl` 向自己的 endpoint 发消息验证 | 无（可用 ntfy 网页或命令行） |
| P2 | 服务端订阅接口 + `instance.changed` / `content.*` 事件 | Service-Newsite 改动 |
| P3 | 论坛事件（webhook 或轮询） | 论坛侧 |
| P4 | 状态告警 | 状态服务 |
| P5 | Web Push（NextPush）加密 + VAPID | 服务端加密库 |
| P6 | 主应用复用同一协议 | 主应用 |

P1 不依赖任何服务端改动，可以先独立验收；
P2 之后每类事件只需在服务端加一个发送点，App 不用改。

---

## 8. 测试清单

- [ ] 未安装分发器：开关给出提示，应用其他功能正常
- [ ] 首次开启：系统分发器选择界面出现，返回后能拿到 endpoint
- [ ] endpoint 上报成功；重复开启不产生重复订阅
- [ ] 收到 `push.test` 显示通知；点击进入首页
- [ ] 修改分发器 / 重装分发器：endpoint 更新，服务器旧记录被替换
- [ ] 关闭开关：本地注销 + 服务器记录删除
- [ ] 退出登录：订阅删除，不再收到该账号事件
- [ ] Android 13+ 拒绝通知权限：注册仍成功，设置页提示权限
- [ ] 畸形 JSON / 超长消息 / 未知 `type`：忽略且不崩溃
- [ ] 同事件重复投递：只显示一条
- [ ] 论坛 token 与主站 token 不进入推送链路
- [ ] 深色 / 浅色、中 / 英、状态栏避让与其他页面一致

---

## 9. 风险与备选

| 风险 | 处理 |
| --- | --- |
| 用户没有安装分发器 | 设置页引导安装；推送是可选功能 |
| ROM 杀分发器后台 | 提示将分发器加入电池白名单 |
| 推送不保证送达 | 关键状态仍以 App 内刷新为准，推送只做提醒 |
| Web Push 端点需要加密 | P1–P4 先只支持普通端点；P5 补 VAPID / RFC8291 |
| Flarum 没有 webhook 扩展 | 服务端定时轮询，按 `lastPostedAt` 去重 |
| 通知过多 | 服务端聚合 + 主题订阅 + 通知渠道可关 |

---

## 10. 参考

- UnifiedPush 规范（Android）：<https://unifiedpush.org/developers/spec/android/>
- Android connector：<https://codeberg.org/UnifiedPush/android-connector>
- 分发器列表：<https://unifiedpush.org/users/distributors/>
- 示例应用：<https://codeberg.org/UnifiedPush/android-example>
