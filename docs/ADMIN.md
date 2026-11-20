# 管理功能设计与迁移记录

> 更新时间：2026-11-18  
> 仓库：`spark-manage-aapp`（`main` 应用为 `spark-androidapp`）  
> 状态：主页内容管理、论坛讨论管理、服务器状态均已迁入本应用；`MainActivity` 是管理首页。

---

## 0. 迁入本应用后的结构

管理入口不再挂在主应用的侧栏上。本应用启动即进入 `MainActivity`（管理首页）：

```text
MainActivity（管理首页）
  ├─ 主页内容   → AdminActivity（新闻 / 联系人 / 开放平台）
  ├─ 论坛管理   → AdminForumActivity（讨论置顶 / 锁定 / 隐藏 / 删除）
  ├─ 服务器状态 → StatusActivity（Komari 节点列表 / 详情）
  ├─ 账号       → AccountActivity（主页 / 状态 / 论坛三个独立登录）
  └─ 设置       → SettingsActivity（实例地址 / 语言 / 主题 / 状态刷新 / 日志）
```

实现要点：

- `MainActivity` 只做路由，并在 `onResume` 显示主页与论坛的登录状态；
- 每个目标页面启动后重新读取实时资料 / 令牌，自行校验权限；
- 论坛管理使用论坛自己的令牌，未登录时引导到账号页论坛 Tab；
- 服务器状态使用独立的 Komari 账号，节点可见性由登录态决定。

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
- 不改动现有行为。

---

## 3. 论坛管理（讨论 MVP 已实现，后续扩展）

### 3.1 目标与当前范围

在 App 内完成常用的 Flarum 管理动作，不要求打开浏览器。

**已实现（MVP）**：

- 讨论：置顶 / 取消置顶、锁定 / 解锁、隐藏 / 恢复、删除；
- 列表：搜索、分页、状态徽标（置顶 / 锁定 / 已隐藏）；
- 操作入口按 Flarum 返回的 `canSticky` / `canLock` / `canHide` / `canDelete` 显示；
- 删除前二次确认；成功后刷新列表。

**后续**：

- 帖子：隐藏 / 恢复、删除；
- 标签：新增、改名、颜色 / 图标、排序、隐藏；
- 用户：查看、启用 / 停用、修改分组；
- 举报 / 审核队列（如果论坛启用了对应扩展）。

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
PATCH  /api/discussions/{id}      # attributes: isSticky / isLocked / isHidden
DELETE /api/discussions/{id}
```

**后续（先抓包确认字段）**：

```text
PATCH  /api/posts/{id}
DELETE /api/posts/{id}
GET    /api/tags
POST   /api/tags
PATCH  /api/tags/{id}
DELETE /api/tags/{id}
GET    /api/users
PATCH  /api/users/{id}
DELETE /api/users/{id}
```

注意：

- `isSticky` / `isLocked` 已按 Flarum JSON:API 约定接入，但**仍需用管理员账号在真实论坛验证**；
- `isHidden` 的写字段也需验证，若论坛版本不接受，改为对应隐藏 / 恢复端点；
- Android 的 `HttpURLConnection` 不接受 `PATCH` 方法，`ForumApi` 实际发送
  `POST` + `X-HTTP-Method-Override: PATCH`；已用匿名请求确认论坛会按 PATCH 路由
  （否则会返回 405）；
- 用户停用 / 分组修改、标签 CRUD 的端点与字段必须逐项实测，不要预设；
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
  ├─ 讨论列表（标题 / 作者 / 时间 / 回复数 / 状态徽标）
  └─ 每行「管理」→ 置顶 / 锁定 / 隐藏 / 删除
```

后续再增加 Tab：

```text
AdminForumActivity
  ├─ Tab: 讨论（已实现）
  ├─ Tab: 帖子
  ├─ Tab: 标签
  └─ Tab: 用户
```

- 讨论行：标题、作者、回复数、置顶 / 锁定 / 隐藏状态、最后活动时间。
- 帖子行：所属讨论、作者、楼层、摘要；操作隐藏 / 删除。
- 标签行：名称、slug、主 / 次标签、讨论数、排序；新增 / 编辑对话框。
- 用户行：用户名、显示名、分组、状态；操作需管理员权限。
- 所有成功写操作后：
  - 刷新当前列表；
  - 不触碰主页内容缓存；
  - 论坛前台无缓存，重新进入即可看到变化。

### 3.5 数据层

- `ForumApi` 扩展了讨论管理方法：`updateDiscussion` / `setSticky` / `setLocked` / `setHidden` / `deleteDiscussion`。
- `ForumRepository` 提供对应的写方法，沿用 401 清 token、错误 detail 透传。
- UI 在 `ui/admin/AdminForumActivity.kt` + `AdminForumAdapter.kt`，不把手写 HTTP 放进 Activity。
- 错误映射：
  - 401 → 论坛登录失效，显示登录入口；
  - 403 → 当前论坛账号无管理权限；
  - 400 / 422 → 展示 Flarum detail；
  - 0 → 网络错误 + 重试。

### 3.6 测试清单

- 未登录论坛进入：显示登录提示；登录返回后自动加载。
- 非管理员账号进入：列表可读，无「管理」按钮或操作返回 403。
- 管理员账号：
  - 置顶 / 取消置顶；
  - 锁定 / 解锁；
  - 隐藏 / 恢复；
  - 删除（二次确认）。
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

## 5. 权限与可见性

管理首页不做权限判断，所有入口始终可见；进入后由目标页面校验：

- 主页内容：`news.edit` / `contact.edit` / `platform.edit`，或 `role == admin`；
- 论坛管理：论坛令牌 + Flarum 返回的 `can*`；
- 服务器状态：游客可见公开节点，状态账号登录后可见隐藏节点；
- 账号 / 设置：无权限限制。

这样避免“主页无权限就把论坛入口藏掉”的耦合，也让旧安装升级后行为可预期。

---

## 6. 后续

1. 在 Code on the Go 构建本应用，修复编译错误。
2. 用管理员账号在真实论坛验证 PATCH / DELETE 字段；修正隐藏动作。
3. 论坛帖子 / 标签 / 用户管理。
4. 主页用户管理 Tab（`AdminApi` 已预留接口）。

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
