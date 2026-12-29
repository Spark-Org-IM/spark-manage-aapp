# spark-manage-aapp — Spark 管理

Spark ORG 的独立管理应用，从主客户端
[`spark-androidapp`](https://git.sparkorg.dpdns.org/Spark-Org/spark-androidapp)
拆分而来。主应用只保留浏览、论坛与账户；管理相关的所有入口和写操作都在这里。

| 项目 | 值 |
| --- | --- |
| 包名 / applicationId | `org.sparkorg.sparkmanage` |
| 应用名 | Spark Manage / Spark 管理 |
| 版本 | `0.1.0`（versionCode 1） |
| 最低 / 目标 SDK | 23 / 36 |
| release 混淆 | 关闭（开源项目，保留类名与行号） |

## 下载与正式发布源

正式发布只通过自建的 F-Droid 仓库分发（与主应用同一个仓库、同一把签名密钥）：

```
https://fdroid.sparkorg.dpdns.org/repo?fingerprint=4f4a990cdce1f658184baba1a92db1396306ce2dc522a620acaffea1c62863cb
```

添加仓库时请核对仓库签名指纹（F-Droid 会校验仓库元数据签名）：

```
4F4A 990C DCE1 F658 184B ABA1 A92D B139
6306 CE2D C522 A620 ACAF FEA1 C628 63CB
```

- 从该仓库安装的 APK 使用仓库签名密钥签名，可直接覆盖升级。
- 其他来源（例如 GitHub Releases 上的 CI 产物）**未签名或不使用该密钥**，不能直接覆盖安装，需要重新签名或先卸载。

## 功能

- **主页内容管理**：新闻 / 联系人 / 开放平台列表，按账号权限动态显示 Tab；
  新增、编辑、删除走 v2 管理 API；编辑器按 `/api/v2/site.json` 的语言列表动态生成；
  首页新闻置顶 picker（增 / 删 / 上移 / 下移，409 冲突刷新后重试）。
- **论坛管理**：Flarum 讨论列表、搜索、分页；按 `can*` 提供置顶 / 锁定 / 隐藏 / 删除；
  使用论坛自己的令牌，与主站 `spark_...` 令牌完全隔离。
- **站点管理**：通知中心与定时通知、本地收件箱与四态工作状态、用户组、
  站点账号（角色与四态授权）；写操作按服务端权限与管理员护栏显示或拒绝。
- **服务器状态**：Komari 节点列表与详情、轮询、指标图表；状态账号独立登录；
  状态地址与刷新间隔可在设置页调整。
- **账号**：主页 / 状态 / 论坛三个独立选项卡，Device Code 与密码登录；
  所有令牌保存在 `EncryptedSharedPreferences`，不存密码。
- **界面**：中英双语（跟随系统 / English / 简体中文）；浅色 / 深色 / 跟随系统；
  Android 12+ 可选从桌面壁纸取色的动态主题，低版本继续使用内置配色，`minSdk` 保持 23。
- **设置**：实例地址（同步源 / 主业务 / 论坛 / 状态）、语言、主题与主题色、状态刷新间隔、日志开关。

## 结构

```text
app/src/main/java/org/sparkorg/sparkmanage/
  MainActivity.kt            管理首页：五个入口 + 登录状态
  AccountActivity.kt         账号选项卡宿主
  AccountFragment.kt         单个账号的登录 / 资料 / 退出
  SettingsActivity.kt        设置导航宿主
  StatusActivity.kt          状态导航宿主
  SparkApplication.kt        启动时同步实例地址

  data/                      数据层
    AdminApi.kt              主页内容管理 API（列表 / raw / 保存 / 删除 / 用户接口预留）
    AccountRepository.kt     HOME / STATUS / FORUM 三种账号
    AccountBackend.kt        登录抽象与资料模型
    SiteBackend.kt           主站密码登录与资料
    SiteAuthApi.kt           主站 v2 认证端点
    SiteWebLogin.kt          Device Code + 个人令牌
    SessionStore.kt          主站 / 状态令牌的加密存储
    ForumSessionStore.kt     论坛令牌的独立加密存储
    ForumApi.kt              Flarum JSON:API（浏览 + 发帖 + 管理写操作）
    ForumRepository.kt       论坛数据门面
    KomariApi.kt             Komari HTTP
    KomariRepository.kt      节点列表、在线判定、缓存
    KomariModels.kt          节点 / 指标模型
    KomariBackend.kt         状态账号登录
    MetricsHistoryStore.kt   指标历史
    InstanceConfigRepository.kt  四个实例地址
    InstanceSyncService.kt   services.json 同步与凭据测试
    SettingsRepository.kt    状态刷新间隔等偏好
    ContentCache.kt          磁盘内容缓存
    NewsRepository.kt        首页新闻 picks 解析（管理 picker 使用）
    AppLog.kt / AppLanguageManager.kt / AppThemeManager.kt

  ui/admin/                  主页内容管理 + 论坛管理
  ui/status/                 Komari 节点列表与详情
  ui/settings/               设置页与实例地址编辑
```

## 与主应用的关系

| 应用 | 保留 |
| --- | --- |
| `spark-androidapp` | 首页、新闻、联系人、搜索、论坛浏览 / 发帖 / 回复、账户、设置 |
| `spark-manage-aapp` | 主页内容管理、论坛管理、服务器状态、账号、设置 |

- 两个应用独立安装、独立版本号、独立签名配置。
- 论坛令牌与主站令牌互不共享；迁移后由本应用重新登录。
- 服务器状态（Komari）页面、状态账号、状态地址与刷新间隔全部在本应用。

## 构建

本仓库与主应用使用相同的 Gradle / AGP 版本，签名配置从
`/storage/emulated/0/Keys/APK/signing.properties` 读取（可用
`SPARK_SIGNING_PROPS` 覆盖）。

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

当前开发环境没有 JDK / Android SDK，构建由 Code on the Go 执行。

## 持续集成

GitHub Actions（`.github/workflows/android.yml`）：

- **每次推送和 PR**（任意分支、任意标签）都执行完整构建验证：`assembleDebug assembleRelease test`。
- **推送 `v*` 标签**时，在验证通过后创建 GitHub Release，附上
  `sparkmanage-<tag>-unsigned.apk`（未签名 release）和 `sparkmanage-<tag>-debug.apk`（debug 签名）。
  这些只是构建产物，签名需要自行处理后再分发；正式分发仍以 F-Droid 仓库为准。

## 仓库

- 主仓库（Gitea）：<https://git.sparkorg.dpdns.org/Spark-Org/spark-manage-aapp>
- GitHub 镜像：<https://github.com/Spark-Org-IM/spark-manage-aapp>

## 文档

- [`docs/ADMIN.md`](docs/ADMIN.md)：管理首页结构、权限、主页 / 论坛 / 状态管理设计。
- [`docs/EXTENSIONS.md`](docs/EXTENSIONS.md)：声明式扩展清单，新增管理页面不必改代码。
- [`docs/PUSH.md`](docs/PUSH.md)：UnifiedPush 推送实现（站内通知）。
- [`docs/PORTING.md`](docs/PORTING.md)：状态功能从主应用剥离时的接线说明。
- [`docs/TRANSLATING.md`](docs/TRANSLATING.md)：界面翻译规范与 Weblate 组件配置。

## 许可

与源项目一致（Spark ORG 开源项目）。
