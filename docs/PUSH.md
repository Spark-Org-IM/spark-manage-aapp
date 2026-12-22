# UnifiedPush 推送（管理端）

> 更新时间：2026-12-02  
> 状态：已实现（管理端 `org.sparkorg.sparkmanage`）  
> 传输：UnifiedPush，不依赖 Google FCM；用户安装 ntfy / NextPush 等分发器。

本文只描述**代码中实际存在**的协议与限制。早期设计里的
`/api/v2/push/subscribe|unsubscribe|test`、`topics`、`push_target`
等字段并不存在，已从文档删除。

---

## 1. 实际链路

```text
设置页打开推送
  → UnifiedPush.register(instance = "spark")
  → 分发器回调 PushService.onNewEndpoint(endpoint)
  → PushManager 在站点创建出站 Hook：
       POST /api/v2/me/hooks
       { direction:"out", name:"UnifiedPush (Android)",
         target_url: endpoint, format:"json" }
  → 站点发布通知时 POST 到 endpoint
  → 分发器把原始 body 交给 SparkPushService.onMessage()
```

- 认证：主页账号的 `spark_...` 个人令牌以 `Authorization: Bearer` 发送；
  旧会话使用 `spark_admin` Cookie。**论坛与状态令牌不进入推送链路。**
- Hook 列表：`GET /api/v2/me/hooks.json`；删除：`POST /api/v2/me/hooks/{id}/delete`。
- 每次拿到新 endpoint 都会对齐 Hook：复用指向当前 endpoint 的那条，删除本 App
  的旧 Hook（站点最多 10 条 Hook）。
- 关闭推送：`UnifiedPush.unregister()` + 删除服务器 Hook。

### 能收到什么

站点当前只把**站内通知**投递到出站 Hook。信封形如：

```json
{
  "event": "notice.publish",
  "notice": {
    "id": 123,
    "title": "维护通知",
    "body": "今晚 23:00 …",
    "level": "warn",
    "link": "https://…",
    "target": "all",
    "titleI18n": { "zh-cn": "…", "en-us": "…" },
    "bodyI18n": { "zh-cn": "…", "en-us": "…" }
  },
  "sentAt": "2026-12-02T09:00:00+00:00"
}
```

论坛桥接（举报 / 审核 / 被举报私信）由服务端生成定向通知，事件类型为
`forum.flag` / `forum.approval`，`notice.link` 指向论坛。

客户端接受的事件类型只有：

- `notice.publish`
- `push.test`
- `forum.flag`
- `forum.approval`

其它事件直接丢弃。也兼容 ntfy 风格的 `{title, message}` 与纯文本消息；
纯文本仅用于分发器自测。

### 广播限制

站点目前按**精确目标**匹配出站 Hook：广播通知只发给管理员创建的广播 Hook，
个人 Hook 只收到发给本账号的定向通知。因此普通成员的个人 Hook 收不到广播，
除非服务端按需求文档 `needch.md` §2 改成投递队列并把广播扇出到所有启用的
个人 Hook。App 侧无需改动即可受益。

---

## 2. 客户端处理顺序

`SparkPushService.onMessage()`：

1. 解析并校验事件类型（见上）；
2. **先写入本地收件箱** `AdminInboxStore`（最新 200 条，按消息 id 去重）；
3. 按消息 id 去重，重复投递不再弹通知；
4. 交给 `PushNotifications.show()` 决定是否弹系统通知。

`PushNotifications` 的过滤顺序：

| 条件 | 结果 |
| --- | --- |
| 工作状态 `DND` | 不弹（仍进收件箱） |
| 工作状态 `BUSY` / `REST` | 只弹 `forum.flag` / `forum.approval` / `notice.publish` |
| 工作状态 `WORK` | 全部弹 |
| 系统通知权限关闭 | 不弹 |
| 系统「勿扰」`INTERRUPTION_FILTER_NONE` | 不弹 |

- 通知渠道固定为 `spark_push`（名称来自 `push_channel_name`）。
- 同一通知 id 使用稳定通知 ID，更新而不是堆叠。
- 点击通知进入 `MainActivity`；正文里只有标题、摘要和可选链接，不给正文数据
  任何可信度，打开页面后仍由页面重新请求。
- UnifiedPush 不转发 `X-Spark-Signature`，因此 App 不做 HMAC 校验；安全性依赖
  endpoint（能力 URL，保存在加密偏好中）。

---

## 3. 本地收件箱

`data/AdminInboxStore.kt` 用 SharedPreferences 保存一个 JSON 数组，条目字段：

- `id`（消息 id，去重）
- `event`（事件类型）
- `title` / `body`
- `receivedAt`（毫秒时间戳）
- `read`（已读）
- `target`（`flags` / `notices` / `home`）
- `link`（可选外链）

保留最近 200 条；新事件插入队首。主页「收件箱」行显示未读数，
`AdminInboxActivity` 支持逐条已读、全部已读和按 `target` 跳转：

- `forum.flag` / `forum.approval` → 举报队列
- `notice.publish` → 通知管理
- 其它 → 管理首页

---

## 4. 已知限制

- 分发器不在线时不保证送达；关键状态仍以 App 内刷新为准。
- ntfy 作为分发器时，ntfy 自身也会显示该 topic 的消息，可在 ntfy 里静音。
- 站点只允许公网 Hook 地址（`urlIsPublic`），自建 ntfy 必须能从服务器访问。
- 论坛 / 状态事件要到达个人 Hook，依赖服务端桥接与投递队列（`needch.md` §2、§5）。
- Android 13+ 的通知权限在用户打开推送开关时申请，不在启动时弹。

---

## 5. 测试清单

- [ ] 未安装分发器：开关提示安装，其它功能正常
- [ ] 首次开启：选择分发器，返回后拿到 endpoint 并创建 Hook
- [ ] 收到 `push.test` / `notice.publish`：弹通知并进入收件箱
- [ ] `BUSY` / `REST`：只有举报、审核、通知类弹；收件箱仍有全部事件
- [ ] `DND`：全部静默，收件箱仍有事件
- [ ] 系统通知权限关闭或系统勿扰：不弹，收件箱仍有事件
- [ ] 同一消息重复投递：只弹一次，收件箱不重复
- [ ] 修改分发器 / 重装：Hook 指向新 endpoint，旧 Hook 被清理
- [ ] 关闭推送 / 退出登录：本地注销并删除服务器 Hook
- [ ] 深色 / 浅色、中 / 英与状态栏避让与其他页面一致

---

## 6. 参考

- UnifiedPush 规范（Android）：<https://unifiedpush.org/developers/spec/android/>
- Android connector：<https://codeberg.org/UnifiedPush/android-connector>
- 分发器列表：<https://unifiedpush.org/users/distributors/>
