# 管理功能设计与迁移记录

> 更新时间：2026-12-02  
> 仓库：`spark-manage-aapp`（`main` 应用为 `spark-androidapp`）  
> 状态：主页内容、通知管理、收件箱与工作状态、用户组、站点账号、论坛举报 / 讨论 / 用户、服务器状态均已迁入本应用；`MainActivity` 是管理首页。

---

## 0. 迁入本应用后的结构

管理入口不再挂在主应用的侧栏上。本应用启动即进入 `MainActivity`（管理首页）：

```text
MainActivity（管理首页）
  ├─ 主页内容   → AdminActivity（新闻 / 联系人 / 开放平台）
  ├─ 通知管理   → AdminNoticesActivity（列表 / 新建 / 编辑 / 删除）
  ├─ 收件箱     → AdminInboxActivity（推送事件、未读、深链）
  ├─ 论坛管理   → AdminForumActivity（讨论置顶 / 锁定 / 隐藏 / 删除）
  │                 ├─ AdminForumFlagsActivity（举报队列）
  │                 ├─ AdminForumDiscussionActivity（讨论上下文）
  │                 └─ AdminForumUsersActivity（用户搜索 / 禁言 / 分组 / 删除）
  ├─ 用户组     → AdminGroupsActivity（权限包 / 成员 / 四态授权）
  ├─ 用户       → AdminUsersActivity（站点账号 / 角色 / 四态授权 / 改密 / 删除）
  ├─ 服务器状态 → StatusActivity（Komari 节点列表 / 详情）
  ├─ 账号       → AccountActivity（主页 / 状态 / 论坛三个独立登录）
  └─ 设置       → SettingsActivity（实例地址 / 语言 / 主题 / 状态刷新 / 日志 / 推送）
```

实现要点：

- `MainActivity` 只做路由，并在 `onResume` 显示主页与论坛的登录状态、未读徽标；
- 通知管理入口按 `settings.manage` 权限显示 / 隐藏；论坛用户入口需要论坛登录；
- 每个目标页面启动后重新读取实时资料 / 令牌，自行校验权限；
- 论坛管理使用论坛自己的令牌，未登录时引导到账号页论坛 Tab；
- 服务器状态使用独立的 Komari 账号，节点可见性由登录态决定；
- 工作状态（工作 / 忙碌 / 休息 / 勿扰）在首页切换并持久化，只影响推送是否打断。

## 1. 为什么分服务管理

主页、论坛、状态是三套独立系统：

| 服务 | 系统 | 认证 | 数据 |
| --- | --- | --- | --- |
| 主页 | Spark ORG v2 | `spark_...` 个人令牌 / 会话 | 新闻、联系人、开放平台 |
| 论坛 | Flarum | `/api/token` 论坛令牌 | 讨论、帖子、标签、用户 |

三者权限互不继承。因此管理首页分别展示入口，各页面分别校验，不能用一个“管理员”开关覆盖全部。

---

## 2. 主页管理（已实现）

- 入口：管理首页 → 主页内容。
- 权限：`news.edit` / `contact.edit` / `platform.edit`，或 `role == admin`。
- 页面：`AdminActivity`，按权限动态生成新闻 / 联系人 / 开放平台 Tab。
- 编辑：`AdminEditActivity`，语言列表来自 `/api/v2/site.json` 的 `languages`，保存基于 `history.json` 的原始 payload。
- 首页置顶：新闻 Tab 溢出菜单进入 `AdminHomeNewsActivity`。
- 联系人「账号为主」（2026-12-03 网页改版）：
  - 编辑器把「关联账号」放在最前，显示 `id · 昵称`，可「选择 / 清除」；
  - 候选优先来自 `GET /api/v2/users.json`（需要 `users.manage`；0.10.2 起返回数字 `id`）；
  - 没有 `users.manage` 时改用仅需登录的 `GET /api/v2/{lang}/user-search.json?q=`
    （0.10.2 起同样返回 `id`），输入用户名/昵称搜索后选择；
  - 搜索也不可用时再退化为手填数字 ID，服务端保存时会校验；
  - 显示名改为可选，留空由服务端回退到关联账号昵称；
  - 保存时把 `userId` 写回原始 payload，未关联则删除该键。
- 不改动现有行为。

## 2.1 通知管理（已实现）

- 入口：管理首页 → 通知管理；需要主页账号的 `settings.manage` 权限（管理员隐含）。
  无权限时首页入口隐藏，直接打开页面由服务端拒绝并提示。
- 数据层：`data/NoticeAdminApi.kt`，复用 `AdminApi` 的鉴权（Bearer 个人令牌 /
  `spark_admin` Cookie）。
- 端点：
  - `GET /api/v2/admin/notices.json`
  - `GET /api/v2/admin/notices/{id}.json`
  - `POST /api/v2/admin/notices/save`
  - `POST /api/v2/admin/notices/{id}/delete`
- 页面：`AdminNoticesActivity` 列表（标题、级别、目标、启用状态、时间），
  点击编辑、删除二次确认、FAB 新建。
- 编辑：`AdminNoticeEditActivity`
  - 标题 / 正文各有 `zh-cn`、`en-us` 两个输入框，每种字段至少填一种语言；
  - 级别 `info / success / warn / danger`；
  - 链接、启用开关；
  - 定时 `starts_at` / `ends_at`，可留空，格式 `YYYY-MM-DD HH:MM`；
  - 目标：广播（`target=""`）/ 单个用户名（`target`）/ 多个用户名
    （逗号或空白分隔 → `target_users`）。两者互斥；多目标仅新建时可选
    （服务端按账号各存一条，编辑时隐藏该选项）。
- 写入契约（0.10.0）：
  - 发布开关的字段名是 `active`，不是 `enabled`；列表/详情读取两者都兼容。
  - 列表/详情里的 `target` 是分类（`all` / `user`），用户名在 `targetUsers`；
    编辑广播通知时不能把 `target=all` 当用户名回填。
  - 多目标响应带 `targetUsers`；单条定向通知为 `[username]`。

## 2.2 收件箱与工作状态（已实现）

- 工作状态：`data/WorkStatusStore.kt`，四态 `WORK / BUSY / REST / DND`，默认
  `WORK`，SharedPreferences 持久化。首页顶部单选切换。
- 本地收件箱：`data/AdminInboxStore.kt`，保存最近 200 条管理事件
  （id / 事件类型 / 标题 / 正文 / 时间 / 已读 / 深链目标 / 外链），JSON 存
  SharedPreferences。
- 推送到达时（`SparkPushService`）**所有事件先写入收件箱**，再按状态决定是否弹
  系统通知：
  - `WORK`：全部弹；
  - `BUSY` / `REST`：只弹 `forum.flag` / `forum.approval` / `notice.publish`；
  - `DND`：全部静默（仍进收件箱）；
  - 同时尊重系统通知权限与系统勿扰。
- 页面：`AdminInboxActivity` 列表、未读标记、点击按目标跳转
  （举报 → 举报队列，通知 → 通知管理，其它 → 首页）、全部已读。
- 主页「收件箱」行显示未读数徽标。

## 2.3 用户组（已实现）

- 入口：管理首页 → 用户组；读取需要 `users.manage`，写入仅管理员。
- 数据层：`data/GroupApi.kt`。
- 端点：
  - `GET /api/v2/groups.json`（同时返回权限词表 `permissions`）
  - `GET /api/v2/groups/{id}.json`
  - `POST /api/v2/groups/create` / `{id}/save` / `{id}/delete`
  - `POST /api/v2/groups/{id}/members/add|remove`
- 权限使用站点 0.9.0 起的四态模型：每个权限一行四选一
  `1 允许 / 2 需审核 / 3 未授予 / 4 禁止`，写入 `permissionStates`。
  不能再发旧的扁平 `permissions` 数组，否则「需审核/禁止」会被改成「未授予」。
- 成员逐个增删，接口返回整个组后直接刷新，不再二次 GET。

## 2.4 站点账号（已实现）

- 入口：管理首页 → 用户；读取需要 `users.manage`，角色 / 授权 / 改密 / 删除
  的写操作仅管理员（服务端与网页面板同一套护栏：不能降级自己、至少保留一名
  管理员、非管理员不能操作管理员账号）。
- 数据层：`data/AdminUserApi.kt`，复用 `AdminApi` 的鉴权与 HTTP 管线。
- 端点：
  - `GET /api/v2/users.json?limit=&offset=`（`hasMore` / `total` 分页）
  - `GET /api/v2/users/{username}.json`（本人授权、组授权、最终生效、所属组）
  - `POST /api/v2/users/create`
  - `POST /api/v2/users/{username}/password`
  - `POST /api/v2/users/{username}/role`
  - `POST /api/v2/users/{username}/delete`
- 列表 `AdminUsersActivity`：显示名、`@username`、角色与已授予数量、最后登录；
  滚动到底自动加载下一页；FAB 新建账号（用户名 / 显示名 / 密码 / 角色）。
- 详情 `AdminUserDetailActivity`：
  - 角色三选一 `user / guest / admin`；
  - 权限同样使用四态 `1 允许 / 2 需审核 / 3 未授予 / 4 禁止`，按服务端词表
    动态生成；写入 `permissionStates`；
  - 角色不是 `user` 时直接授权置灰（服务端会重置为「未授予」）；
  - 展示所属组与最终生效权限；改密、删除（二次确认）。
- 响应里 `group_permission_states` / `effective_permission_states` 也按四态
  解析；旧的扁平 `permissions` 数组按「列出 = 允许」兼容。

---

## 3. 论坛管理（讨论 / 举报 / 用户已实现）

### 3.1 目标与当前范围

在 App 内完成常用的 Flarum 管理动作，不要求打开浏览器。

**已实现（MVP + 扩展）**：

- 讨论：置顶 / 取消置顶、锁定 / 解锁、隐藏 / 恢复、删除；
- 列表：搜索、分页、状态徽标（置顶 / 锁定 / 已隐藏 / 私信）；
- 操作入口按 Flarum 返回的 `canSticky` / `canLock` / `canHide` / `canDelete` 显示；
- 删除前二次确认；成功后刷新列表。

**已实现（举报与用户）**：

- 举报队列 `AdminForumFlagsActivity`：举报原因、帖子摘要、作者、时间、是否私信；
  操作忽略（撤举报）、隐藏帖子、删除帖子、打开讨论上下文；支持按讨论过滤。
- 讨论上下文 `AdminForumDiscussionActivity`：标题、私信徽标、帖子列表；
  帖子按 `canHide` / `canDelete` 提供隐藏 / 删除。
- 用户管理 `AdminForumUsersActivity`：搜索、禁言（1 / 7 / 30 天 / 永久 + 原因）、
  解除禁言、改昵称、改用户组、删除（二次确认）；动作按 `canSuspend` /
  `canEdit` / `canEditGroups` / `canDelete` 显示。
- 被举报私信：讨论带 `isPrivateDiscussion` 时显示「私信」徽标，可直接打开查看；
  客户端不做额外限制，权限由 Flarum 判定。

**后续**：

- 标签：新增、改名、颜色 / 图标、排序、隐藏；
- 举报队列的稳定服务端过滤（当前按讨论过滤是客户端筛选已加载页）。

### 3.2 认证与权限

- 复用账户页「论坛」Tab 的 Flarum 令牌（`Authorization: Token ...`），**不新增密码存储**。
- 管理权限由 Flarum 用户组决定；App 只根据接口返回的 `can*` 字段 / 管理端点结果展示或拒绝操作。
- 未登录论坛时，管理页显示“请先登录论坛”，按钮跳转账户页论坛 Tab；登录返回后自动加载。
- 若当前论坛账号不是管理员：
  - 列表仍可浏览；
  - 单条没有 `can*` 权限时隐藏「管理」按钮；
  - 服务端 403 时提示无权限。
- 当前 `/api` 里 `canCreateAccessToken` 为 false；不要假设可以创建独立的管理访问令牌。
- 高风险操作（删除讨论、删除用户、批量隐藏）必须二次确认，并显示目标标题 / 用户名。

### 3.3 端点（已用 / 待实测）

Flarum 的写操作与前台共用 JSON:API，管理动作依赖当前账号权限。

**本轮已接入**：

```text
GET    /api/discussions?filter[q]=…          # 讨论列表 / 搜索
GET    /api/discussions/{id}                 # 讨论详情
GET    /api/posts?filter[discussion]={id}    # 讨论内帖子
PATCH  /api/discussions/{id}                 # isSticky / isLocked / isHidden
DELETE /api/discussions/{id}

GET    /api/flags?sort=-createdAt&page[limit]=20&page[offset]=0
DELETE /api/posts/{id}/flags                 # 撤销该帖全部举报
PATCH  /api/posts/{id}                       # isHidden / content
DELETE /api/posts/{id}

GET    /api/users?filter[q]=…&page[limit]=20&page[offset]=0
GET    /api/users/{id}
PATCH  /api/users/{id}                       # suspendUntil / suspendReason / displayName / email
PATCH  /api/users/{id}                       # relationships.groups
DELETE /api/users/{id}
GET    /api/groups                           # 用户组选择
```

**待验证**：

```text
GET    /api/tags
POST   /api/tags
PATCH  /api/tags/{id}
DELETE /api/tags/{id}
```

注意：

- 举报队列需要 `discussion.viewFlags`；被举报私信还需
  `user.viewPrivateDiscussionsWhenFlagged`。权限全部由 Flarum 判定，客户端只按
  返回的 `can*` 字段显示动作。
- `isSticky` / `isLocked` / `isHidden`、用户禁言字段与分组关系仍**必须**用管理员
  账号在真实论坛验证；字段不被接受时服务端会返回 400 / 422，客户端展示 detail。
- `canSuspend` / `canEdit` / `canEditGroups` / `canDelete` 来自 `/api/users/{id}`；
  缺失时对应动作不显示。
- 永久禁言没有 Flarum 原生标记，客户端发送一个远期 `suspendUntil`（当前为 100 年）。
- Android 的 `HttpURLConnection` 不接受 `PATCH` 方法，`ForumApi` 实际发送
  `POST` + `X-HTTP-Method-Override: PATCH`；已用匿名请求确认论坛会按 PATCH 路由
  （否则会返回 405）。
- 所有请求继续走 `ForumApi` 的同一套：
  - 15 秒超时；
  - 只接受同源 `links.next`；
  - 401 清论坛令牌；
  - 错误 detail 不写日志。
- 分页沿用 `page[limit]` / `page[offset]`。

### 3.4 页面结构（当前）

```text
AdminForumActivity
  ├─ 搜索框
  ├─ 讨论列表（标题 / 作者 / 时间 / 回复数 / 状态徽标：置顶 / 锁定 / 隐藏 / 私信）
  └─ 每行「管理」→ 置顶 / 锁定 / 隐藏 / 删除 / 查看举报

AdminForumFlagsActivity（可带 discussion_id 过滤）
  └─ 举报行 → 忽略 / 隐藏帖子 / 删除帖子 / 打开讨论

AdminForumDiscussionActivity
  ├─ 标题、作者、时间、私信 / 隐藏徽标
  └─ 帖子行 → 隐藏 / 恢复 / 删除

AdminForumUsersActivity
  ├─ 搜索框
  └─ 用户行 → 禁言 / 解除禁言 / 改昵称 / 改用户组 / 删除
```

- 讨论行：标题、作者、回复数、置顶 / 锁定 / 隐藏 / 私信状态、最后活动时间。
- 所有成功写操作后：
  - 刷新当前列表；
  - 不触碰主页内容缓存；
  - 论坛前台无缓存，重新进入即可看到变化。

### 3.5 数据层

- `ForumApi` 扩展了讨论 / 帖子 / 举报 / 用户方法：
  - 讨论：`updateDiscussion` / `setSticky` / `setLocked` / `setHidden` /
    `deleteDiscussion`；
  - 帖子：`post` / `updatePost` / `hidePost` / `editPost` / `deletePost`；
  - 举报：`flags` / `flagsPage` / `dismissFlag`；
  - 用户：`users` / `usersPage` / `groups` / `suspendUser` / `unsuspendUser` /
    `editUser` / `setUserGroups` / `deleteUser`。
- `ForumRepository` 提供对应包装，沿用 401 清 token、错误 detail 透传；永久禁言
  的远期时间也在这里生成。
- UI 在 `ui/admin/AdminForum*.kt`，不把手写 HTTP 放进 Activity。
- 错误映射：
  - 401 → 论坛登录失效，显示登录入口；
  - 403 → 当前论坛账号无管理权限；
  - 400 / 422 → 展示 Flarum detail；
  - 0 → 网络错误 + 重试。

### 3.6 测试清单

- 未登录论坛进入：显示登录提示；登录返回后自动加载。
- 非管理员账号进入：列表可读，操作返回 403。
- 管理员账号：
  - 置顶 / 取消置顶、锁定 / 解锁、隐藏 / 恢复、删除（二次确认）；
  - 举报：忽略、隐藏帖子、删除帖子、打开讨论；
  - 用户：搜索、禁言 / 解除、改昵称、改用户组、删除（二次确认）。
- 被举报私信：讨论 / 举报行显示「私信」徽标，可打开讨论上下文。
- 401 / 403 / 400 / 网络超时的提示。
- 论坛前台能看到管理后的变化。
- 不向主站发送论坛令牌，不把 `spark_...` 发给论坛。

---

## 4. 服务器状态（已迁入本应用）

状态功能从主应用剥离后，在本应用中重新接线：

- 入口：管理首页 → 服务器状态 → `StatusActivity`；
- `StatusFragment` / `StatusDetailFragment`：节点列表、轮询、详情、图表；
- `KomariApi` / `KomariRepository` / `KomariModels` / `MetricsHistoryStore`：数据层；
- `KomariBackend` + `AccountRepository.Kind.STATUS`：状态账号登录；
- `InstanceConfigRepository.effectiveStatus`：状态地址（默认 `https://status.sparkorg.dpdns.org`）；
- `SettingsRepository` 的状态轮询间隔与设置页下拉框；
- 菜单文案 `menu_status` / `account_kind_status` / `instance_status_label` 等已恢复。

主应用不再包含以上任何代码；两套应用各自构建、各自发布。

---

## 4.1 站点工具（已实现）

管理首页新增「站点工具」入口（需要 `settings.manage` / `history.revert` /
`tokens.manage` 中任意一项；`AdminToolsActivity` 会再按权限隐藏单行）。
入口指向七个 0.10.2 JSON 页面，均为网页面板的机器接口：

| 页面 | Activity | 接口 | 权限 |
| --- | --- | --- | --- |
| 仪表盘与自检 | `AdminStatusActivity` | `GET /api/v2/status.json` | 登录即可；`checks`/`log` 需 `users.manage` |
| 全局搜索 | `AdminSearchActivity` | `GET /api/v2/search.json?target=&q=` | 每个 target 各自的权限 |
| 历史与回滚 | `AdminHistoryActivity` | `GET /api/v2/history.json`、`POST /api/v2/history/{id}/revert`、`.../revert-entry` | `history.revert`（单条恢复也可用实体编辑权限） |
| API 令牌 | `AdminTokensActivity` | `GET /api/v2/tokens.json`、`POST /tokens/create`、`POST /tokens/{id}/revoke` | `tokens.manage` |
| OAuth 客户端 | `AdminOauthActivity` | `GET /api/v2/oauth/clients.json`、`POST /oauth/clients/create`、`POST /{id}/delete` | `tokens.manage` |
| Webhook | `AdminWebhooksActivity` | `GET /api/v2/admin/hooks.json`、`POST /admin/hooks/save`、`.../{id}/test`、`.../{id}/delete` | `settings.manage` |
| 站点设置 | `AdminSettingsActivity` | `GET /api/v2/settings.json`、`POST /api/v2/settings/save`、`/forget`、`/smtp/test`、`/ntfy/test` | `settings.manage` |

实现约定：

- 一次性明文（令牌 `plaintext`、OAuth `client_secret`、Webhook `token`/`secret`）
  只在创建响应中出现；`PlaintextDialog` 风格的不可取消对话框 + 复制按钮，
  并原样显示服务端 `warning`。
- 令牌页只查询 `kind=service`；个人令牌必须在服务端指定 `creator` 才能列出，
  客户端刻意不提供这个批量入口。
- 历史页强制二次确认，「回滚到此」会把整套内容重置到该操作，影响面写在
  确认文案里；「仅恢复此条」只恢复 `entity/slug`。用户类操作隐藏恢复按钮。
- 站点设置按 `Settings::fields()` 的字段表在客户端渲染（接口只返回值，不返回
  字段元数据）。`oauth` 键与多目标 `ntfy.entries` 是只读提示：面板的保存会
  重建整个列表，扁平 API 无法安全表达。密钥字段显示 `********`，原样提交即
  保留已存值。
- 401 提示登录并退出页面，403 提示无权限，其余错误显示服务端 message。
  所有请求在单线程 executor 中执行，UI 更新前检查 `isFinishing || isDestroyed`。

---

## 5. 权限与可见性

管理首页只对需要主页权限的入口做可见性控制，其余入口进入后由目标页面校验：

- 主页内容：`news.edit` / `contact.edit` / `platform.edit`，或 `role == admin`；
- 通知管理：`settings.manage`，或 `role == admin`；无权限时首页入口隐藏；
- 站点工具：`settings.manage` / `history.revert` / `tokens.manage` 任意一项；
  无任何一项时首页入口隐藏，进入后每一行还会按各自权限再过滤；
- 用户组 / 用户：`users.manage`，或 `role == admin`；无权限时首页入口隐藏，写入仅管理员；
- 收件箱 / 工作状态：本地功能，无权限限制；
- 论坛管理 / 举报 / 用户：论坛令牌 + Flarum 返回的 `can*`；论坛用户入口需要论坛已登录；
- 服务器状态：游客可见公开节点，状态账号登录后可见隐藏节点；
- 账号 / 设置：无权限限制。

这样避免“主页无权限就把论坛入口藏掉”的耦合，也让旧安装升级后行为可预期。

---

## 6. 后续

1. 用管理员账号在真实论坛验证 PATCH / DELETE 字段、禁言字段与分组关系。
2. 标签管理（新增 / 改名 / 颜色 / 排序 / 隐藏）。
3. 举报队列的服务端稳定过滤（当前按讨论过滤为客户端筛选已加载页）。
4. 服务端投递队列与广播扇出（`needch.md` §2）完成后，普通账号的个人 Hook 才能收到广播。

新增管理页面的方式见 [EXTENSIONS.md](EXTENSIONS.md)：
接口优先用声明式清单描述，避免每加一个功能就重构一次界面。

服务器侧变更提醒（内容、论坛、状态、实例地址）见 [PUSH.md](PUSH.md)：
使用 UnifiedPush，不依赖 Google FCM，可自建分发通道。

---

## 7. 约束

- 不修改 `~/Projects/Service-Newsite`；Web / Flarum 侧需要改动时只写需求。
- 不修改、不推送 `main`。
- 不把密码、令牌、Cookie、邮箱写入日志或文档。
- 论坛管理令牌仍只存论坛自己的加密存储；状态管理令牌仍只存状态账户会话。
- 高风险操作必须二次确认。
- 所有管理请求必须在后台线程执行。
