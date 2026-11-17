# 剥离与接入说明

本目录只保存「服务器状态」功能的源码与资源（来源提交 `24f0bfa`，主应用在 `4d1e264` 中移除）。功能原本嵌在 Spark ORG 主客户端里，
和主站账号、论坛账号、实例地址配置共用同一套 UI 与存储。要把它做成独立软件，
下面这些接线点需要重新实现或复制。

## 1. 直接可复用的部分

| 文件 | 说明 | 外部依赖 |
| --- | --- | --- |
| `KomariApi.kt` | 所有 HTTP 调用 | `AppLog`、`InstanceConfigRepository.effectiveStatus`、`SessionStore` |
| `KomariModels.kt` | JSON 模型 | 无（仅 `org.json`） |
| `KomariRepository.kt` | 节点列表、在线判定、缓存 | `AppLog`、`SessionStore`、`KomariModels`、`SettingsRepository` |
| `MetricsHistoryStore.kt` | 指标历史 | `AppLog`、`KomariModels` |
| `KomariBackend.kt` | 账号登录后端 | `AccountBackend` / `SignInResult` / `AccountProfile`、`KomariApi`、`InstanceConfigRepository` |
| `ui/status/*` | 列表、详情、图表 | `AppLog`、`KomariRepository`、`SettingsRepository`、`R`、ViewBinding |
| `res/layout/*`、`res/drawable/*` | 布局与图标 | 需要主题属性 `?attr/...`（Material3） |
| `res/values*/strings_status.xml` | 状态功能文案（中英） | 无 |

## 2. 需要在新工程补的依赖

- `AppLog`：简单日志门面，按偏好开关输出。可直接复制主应用
  `data/AppLog.kt`，或换成本项目自己的实现。
- `SessionStore`：`androidx.security:security-crypto` 的
  `EncryptedSharedPreferences`，按 account id 存 token。
  新应用如果只有一个服务，可以简化为单键存储，但**不要**用明文
  `SharedPreferences` 存会话令牌。
- `SettingsRepository` 的状态轮询部分（见第 3 节）。
- `InstanceConfigRepository` 的状态地址部分（见第 3 节）。
- `AccountBackend` / `SignInResult` / `AccountProfile`：`KomariBackend` 依赖的
  登录抽象。新应用只有一个后端，可以直接把 `KomariBackend` 改成普通类，
  去掉这层抽象。
- Gradle：`androidx.recyclerview`、`androidx.fragment`、`androidx.appcompat`、
  `com.google.android.material`、`androidx.security:security-crypto`
  （`minSdk 23` 起）。
- `StatusFragment` 使用 `findNavController()` 和
  `R.id.action_nav_status_to_nav_status_detail`。新应用如果不用 Navigation，
  改成 `startActivity` 打开详情页即可。

## 3. 主应用里被剥离的接线点（原样摘录，供搬迁参考）

### 3.1 账号（原 `data/AccountRepository.kt`）

```kotlin
enum class Kind { HOME, STATUS, FORUM }

Account(
    id = "status",
    displayName = "Status",
    kind = Kind.STATUS,
    endpoint = InstanceConfigRepository.effectiveStatus(context)
)
```

登录/登出会影响节点可见性：管理员登录后才能看到隐藏节点，所以原实现在
`clearSession()` 和 `persistSession()` 里调用 `KomariRepository.invalidateCache()`。
新应用同样需要在登录态变化时清缓存。

### 3.2 状态地址（原 `data/InstanceConfigRepository.kt`）

```kotlin
const val DEFAULT_STATUS_URL = "https://status.sparkorg.dpdns.org"

private const val KEY_STATUS_OVERRIDE = "status_override"
private const val KEY_AUTO_STATUS = "auto_status"

fun statusOverride(context: Context): String? =
    normalizeUrl(prefs(context).getString(KEY_STATUS_OVERRIDE, null))

fun autoStatus(context: Context): String? =
    normalizeUrl(prefs(context).getString(KEY_AUTO_STATUS, null))

fun setStatusOverride(context: Context, raw: String?): Boolean
fun setAutoStatus(context: Context, raw: String?)

fun effectiveStatus(context: Context): String =
    statusOverride(context) ?: autoStatus(context) ?: DEFAULT_STATUS_URL
```

地址来自同步源 `services.json` 的 `services.STATUS`；手动填写优先。
新应用可以只保留「手动地址 + 内置默认」，跳过同步源。

### 3.3 地址同步（原 `data/InstanceSyncService.kt`）

状态分支的逻辑：

```kotlin
parsed.status?.let { status ->
    if (InstanceConfigRepository.statusOverride(context) != null) {
        InstanceConfigRepository.setAutoStatus(context, status)
    } else if (status == oldStatus || !AccountRepository.isSignedIn(context, "status")) {
        InstanceConfigRepository.setAutoStatus(context, status)
    } else {
        when (checkStatusCredential(context, status)) {
            VALID -> setAutoStatus(...)                       // 保留登录
            INVALID -> revokeStatusOnOld(...) + clearSession  // 登出
            UNREACHABLE -> 保留旧地址，下次再试
        }
    }
}
```

```kotlin
private fun checkStatusCredential(context: Context, newBase: String): CredentialCheck {
    val token = SessionStore.getToken(context, "status") ?: return CredentialCheck.INVALID
    return when (KomariApi.checkMeAt(newBase, token)) {
        true -> CredentialCheck.VALID
        false -> CredentialCheck.INVALID
        null -> CredentialCheck.UNREACHABLE
    }
}

private fun revokeStatusOnOld(context: Context, oldBase: String) {
    val token = SessionStore.getToken(context, "status") ?: return
    KomariApi.logoutAt(oldBase, token)
}
```

### 3.4 刷新间隔（原 `data/SettingsRepository.kt`）

```kotlin
const val STATUS_POLL_15S = 15
const val STATUS_POLL_30S = 30
const val STATUS_POLL_60S = 60
const val STATUS_POLL_DEFAULT = STATUS_POLL_30S

fun getStatusPollIntervalSeconds(context: Context): Int =
    prefs(context).getInt("status_poll_interval", STATUS_POLL_DEFAULT)

fun setStatusPollIntervalSeconds(context: Context, seconds: Int)
```

列表页与详情页每次轮询都读取这个值，所以改设置后重新进入页面即生效。

### 3.5 登录界面

原应用把状态账号放在「账号」页的第二个 Tab：

- 用户名 + 密码 → `KomariApi.loginResponse()`；
- 返回 `data.set-cookie.session_token` 作为会话令牌；
- 服务器禁用密码登录时返回 403，对应 `PASSWORD_LOGIN_DISABLED`；
- Komari 没有设备码/网页登录流程，原实现在账号页提供「打开网页登录」兜底。

新应用可以直接做一个登录页，成功后把 token 存进加密存储。

### 3.6 被删掉的 UI 入口

- 抽屉菜单 `nav_status`
- 导航图 `nav_status` / `nav_status_detail`
- 设置页「状态刷新间隔」下拉框
- 实例地址页「状态服务器」输入框
- 管理菜单「状态页管理（计划中）」占位入口

## 4. 开工建议

1. 新建 Gradle 工程，包名建议 `org.sparkorg.sparkmanage`，
   `minSdk 23`、`compileSdk 36`，Material3。
2. 先把 `KomariModels.kt` + `KomariApi.kt` + `KomariRepository.kt` 接进来，
   跑通「匿名拉取节点列表」。
3. 再加 `ui/status` 的列表页与详情页（把 Navigation 换成 Activity 跳转）。
4. 然后加登录页、加密存储、地址配置、刷新间隔。
5. 最后再做可选功能：前台服务/WorkManager 轮询、离线告警、通知。
6. 不要复用主应用的 `spark_...` 令牌——状态服务使用 Komari 自己的
   session token。

## 5. 已知限制

- `KomariRepository` 依赖实时接口 `/api/recent/{uuid}` 判断在线状态；
  该部署的 `/api/records` 历史接口不可用，所以历史曲线由
  `MetricsHistoryStore` 在内存中累积。
- 原实现没有 WebSocket / Pusher，靠固定间隔轮询。
- 代码按原始包名 `org.sparkorg.sparkorg` 保存，方便直接对照源仓库；
  新工程改名时注意 ViewBinding 生成类（如 `FragmentStatusBinding`）也随之变化。
