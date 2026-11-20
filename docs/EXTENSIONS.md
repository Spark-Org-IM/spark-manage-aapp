# 声明式扩展（Extension Manifest）设计

> 状态：设计稿，未实现  
> 目标：新增 / 安装扩展带来的 API 页面时，**只改配置，不改 Kotlin**，不需要重新设计程序结构。

---

## 0. 问题

现在每加一个管理功能，都要同时改 4 处：

1. `data/XxxApi.kt` 写请求与解析；
2. `ui/admin/XxxActivity.kt` 写界面和交互；
3. `res/layout/activity_xxx.xml` 写布局；
4. `values/strings.xml` + `values-zh/strings.xml` 写双语文案。

论坛管理目前只做到「讨论」的置顶 / 锁定 / 隐藏 / 删除；
帖子、标签、用户、举报队列，以及以后 Flarum 安装扩展新增的接口，
都会重复上面这套工作。主站 `/api/v2` 的用户管理同理。

结论：**不要再为每个接口写一个 Activity，改为「配置描述页面，通用引擎渲染」。**

---

## 1. 方案对比

| 方案 | 新增 API 的成本 | 体验 | 风险 |
| --- | --- | --- | --- |
| 每个功能写一个 Activity（现状） | 高：改代码 + 发版 | 最好 | 低 |
| **声明式扩展（推荐）** | **低：加一条 JSON** | 好（列表 / 表单 / 动作） | 低 |
| 原始 API 控制台 | 零 | 差（手填路径和 JSON） | 低 |
| 动态加载 dex / JS 插件 | 零 | 取决于插件 | 高，不采用 |

采用 **「声明式扩展 + 原始控制台兜底」**：

- 常用管理动作写进 manifest，走通用列表 / 表单 / 动作界面；
- manifest 没覆盖的新接口，用原始控制台直接调，**同样不需要发版**；
- 不做动态代码加载，不引入脚本引擎。

---

## 2. 三层结构

```text
扩展清单 (JSON)
   │  assets/extensions.json 内置一份，可被远程地址覆盖
   ▼
扩展加载器 (ExtensionLoader)
   │  校验 schemaVersion / 字段 / 主机白名单，缓存最近一次成功的副本
   ▼
通用引擎
   ├─ 请求执行 (ExtensionApi)：鉴权来源、路径模板、PATCH 兼容、错误映射
   ├─ 数据取值 (JsonPath)：按路径取字段 / 按模板填请求体
   └─ 界面渲染
        ├─ ExtensionPageActivity  列表 + 搜索 + 分页 + 行内动作 + 详情/表单
        └─ ExtensionRawActivity   原始控制台（方法 / 路径 / 请求体 / 响应）
```

### 2.1 清单来源

| 优先级 | 来源 | 用途 |
| --- | --- | --- |
| 1 | 设置里的「扩展清单地址」 | 远程下发，改功能不用发版 |
| 2 | App 内置 `assets/extensions.json` | 离线可用、远程不可达时兜底 |
| 3 | 上次成功解析的缓存副本 | 远程失败时保留已生效的页面 |

远程地址必须 HTTPS；下载体积设上限（如 256 KB）；解析失败保留旧副本，不覆盖。

### 2.2 鉴权来源（沿用现有隔离）

| `auth` | 使用现有存储 | 允许的主机 |
| --- | --- | --- |
| `none` | 无 | 仅匿名公开接口 |
| `home` | `AccountRepository` 的 `spark_...` | 主站根地址 |
| `forum` | `ForumSessionStore` 的 Flarum token | 论坛根地址 |
| `status` | 状态服务会话 | 状态根地址 |

请求执行器**只接受相对路径**，自动拼到对应服务的根地址；
manifest 里写绝对 URL 或其它主机一律拒绝，避免令牌被带去第三方。
这与现在的「论坛令牌与主站令牌完全隔离」一致。

---

## 3. Manifest 结构

### 3.1 顶层

```json
{
  "schemaVersion": 1,
  "minAppVersion": 1,
  "pages": []
}
```

- `schemaVersion` 不认识 → 整个清单拒绝加载，保留旧副本；
- `minAppVersion` 高于当前 `versionCode` → 该页隐藏（不报错）。

### 3.2 页面

```json
{
  "id": "forum.posts",
  "title": { "zh": "帖子管理", "en": "Posts" },
  "auth": "forum",
  "search": { "queryKey": "filter[q]" },
  "list": {
    "method": "GET",
    "path": "/api/posts",
    "query": { "sort": "-createdAt", "page[limit]": "20" },
    "pagination": { "type": "link", "nextPath": "links.next" },
    "itemsPath": "data",
    "idPath": "id",
    "titlePath": "attributes.contentPlain",
    "subtitlePath": "relationships.user.data.id",
    "timePath": "attributes.createdAt",
    "badges": [
      { "label": { "zh": "已隐藏", "en": "Hidden" }, "path": "attributes.isHidden", "equals": true }
    ],
    "detail": {
      "fields": [
        { "label": { "zh": "正文", "en": "Content" }, "path": "attributes.contentHtml", "type": "html" },
        { "label": { "zh": "作者", "en": "Author" }, "path": "attributes.userName", "type": "text" }
      ]
    },
    "actions": [
      {
        "id": "hide",
        "label": { "zh": "隐藏", "en": "Hide" },
        "method": "PATCH",
        "path": "/api/posts/{id}",
        "body": { "data": { "type": "posts", "id": "{id}", "attributes": { "isHidden": true } } },
        "visibleWhen": "attributes.canHide",
        "confirm": true
      }
    ]
  }
}
```

### 3.3 字段类型

| `type` | 渲染 |
| --- | --- |
| `text` | 单行文本 |
| `longtext` | 多行文本 |
| `html` | 受控 HTML（`HtmlCompat`，与论坛详情一致） |
| `bool` | 开关 |
| `select` | 下拉（`options` 静态，或 `optionsPath` 从响应取） |
| `number` | 数字 |
| `time` | 时间格式化 |
| `json` | 只读 JSON 代码块 |

### 3.4 动作

- `method` 支持 `GET` / `POST` / `PATCH` / `DELETE`；
  API 30 以下的 `PATCH` 继续用现有的 `X-HTTP-Method-Override`；
- `path` / `body` 支持 `{id}` 等占位符，来自当前行的 `idPath` 或表单值；
- `visibleWhen` 指向布尔字段（如 Flarum 的 `attributes.canEdit`），为假时隐藏按钮；
- 破坏性动作必须写 `"confirm": true`，引擎统一弹二次确认，显示当前行的标题；
- 失败时把服务端 `errors[0].detail` / `error.message` 原样展示（与现在一致）。

### 3.5 表单（第二阶段）

```json
{
  "form": {
    "method": "PATCH",
    "path": "/api/tags/{id}",
    "fields": [
      { "key": "name", "path": "data.attributes.name", "type": "text", "required": true },
      { "key": "color", "path": "data.attributes.color", "type": "text" },
      { "key": "isHidden", "path": "data.attributes.isHidden", "type": "bool" }
    ],
    "submit": { "zh": "保存", "en": "Save" }
  }
}
```

表单值写回请求体模板后再提交；
`users` 的创建需要额外字段（用户名、邮箱、密码、角色），同样用 `fields` 描述。

---

## 4. 代码结构（新增文件）

| 文件 | 职责 |
| --- | --- |
| `data/ext/ExtensionManifest.kt` | 数据类、解析、校验、双语取值 |
| `data/ext/ExtensionLoader.kt` | assets / 远程 / 缓存三级加载 |
| `data/ext/JsonPath.kt` | 路径取值、占位符替换、模板填充 |
| `data/ext/ExtensionApi.kt` | 统一请求：鉴权、白名单、超时、PATCH、错误映射 |
| `ui/ext/ExtensionHubActivity.kt` | 列出 manifest 页面（也可直接并入管理首页） |
| `ui/ext/ExtensionPageActivity.kt` | 通用列表 / 详情 / 表单 / 动作 |
| `ui/ext/ExtensionRawActivity.kt` | 原始控制台 |
| `assets/extensions.json` | 内置页面清单 |
| `docs/EXTENSIONS.md` | 本文件 |

不改动现有的 `AdminApi` / `ForumApi`；通用引擎复用它们已经验证过的传输细节
（超时、Cookie / Bearer、`HttpURLConnection` 的 PATCH 兼容、401 清理、同源分页校验）。

---

## 5. 安全约束

1. **令牌不出域**：`auth` 决定唯一允许的主机；绝对路径、跨主机跳转一律拒绝。
2. **清单不可注入请求头**：引擎自己构造 `Authorization` / `Content-Type`，
   manifest 只能写 method、相对 path、query、JSON body。
3. **破坏性动作必须二次确认**，并展示目标名称。
4. **远程清单**：HTTPS + 大小上限 + schema 校验 + 最近成功副本；
   解析失败不生效、不覆盖缓存。
5. **不记录**令牌、Cookie、密码；请求日志只记 method + 相对 path + 状态码。
6. 与现有约束一致：论坛令牌不发主站，主站令牌不发论坛。

---

## 6. 落地顺序

| 阶段 | 内容 | 是否发版 |
| --- | --- | --- |
| 1 | 清单模型 + 加载器 + 通用列表/动作 + 原始控制台；内置「论坛讨论」示例页验证 | 是（最后一次） |
| 2 | 内置清单补齐论坛「帖子 / 标签 / 用户」页，用真实管理员账号验证字段 | 否（改 JSON） |
| 3 | 通用表单（标签改名/颜色/排序、用户分组与启停） | 是（引擎能力） |
| 4 | 主站用户管理页（`/api/v2/users.json` 等）用清单描述，替代预留代码 | 否 |
| 5 | 新装 Flarum 扩展的接口：优先加清单；未覆盖的先用原始控制台 | 否 |
| 6 | 清单迁到 GitHub Pages（如 `spark-org-im.github.io/api/extensions.json`），设置页可改地址 | 否 |

阶段 1 之后，**新增接口 = 在 JSON 里加一页**；只有引擎本身需要新能力时才发版。

---

## 7. 非目标

- 不做动态加载 dex / JS 插件：安全风险高，也会破坏「论坛令牌与主站令牌隔离」的边界。
- 不要求修改 `~/Projects/Service-Newsite`：远程清单可以放在任意静态托管上。
- 不替换现有页面：`AdminActivity`、`AdminForumActivity` 等继续工作，
  通用页面与之并存，逐步迁移，避免一次性重构引入回归。
