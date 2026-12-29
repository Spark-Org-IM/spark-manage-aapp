# 翻译 / Translation

Spark 管理应用的界面文案全部放在 Android string resources 中，英文是源语言，
简体中文在 `values-zh/`。资源按功能拆成 `strings.xml` 与 `strings_*.xml` 多个文件，
这种布局可以直接作为 Weblate 的 **Android String Resource** 组件接入，不需要改代码。

## 目录结构

```text
app/src/main/res/values/strings*.xml      # 英文源文案（单语基础文件）
app/src/main/res/values-zh/strings*.xml   # 简体中文（初始翻译，Weblate 后续维护）
app/src/main/res/values-<locale>/strings*.xml  # Weblate 添加的其他语言
app/src/main/res/xml/locales_config.xml   # Android 13+ 每应用语言列表
scripts/check_i18n.py                     # 本地 / CI 校验
```

- 源语言是 English；缺少翻译或翻译为空的条目在运行时回退到英文。
- 新增功能可以在 `values/` 新建 `strings_<feature>.xml`，并同时在 `values-zh/` 建立同名文件。
- 未翻译的键可以暂时缺失，Weblate 可以提交部分翻译；`zh` 是仓库自带的完整语言，
  `scripts/check_i18n.py` 要求它保持完整。
- 所有用户可见的 Kotlin 文案都应通过 `getString(R.string.…)` 读取资源，不要硬编码
  中文字符串或直接写 `android:text="…"`。

## 在代码里添加文案

1. 在 `app/src/main/res/values/strings*.xml` 添加英文 `<string name="…">`。
2. 在 `values-zh/` 的同名文件添加中文翻译（如果暂时缺失，运行时会回退英文）。
3. 不要在 `values/` 里写中文；不要在 Kotlin 里拼接完整句子，动态值使用
   `%1$s` / `%1$d` 这类带位置编号的格式占位符，翻译时可以调整词序。
4. 不需要翻译的键（URL、配置 JSON、包名等）标记 `translatable="false"`。

## 本地校验

```bash
python3 scripts/check_i18n.py
```

脚本会检查：

- 所有 `strings*.xml` 是合法 XML，翻译文件没有源文件里不存在的键；
- 格式占位符（`%1$s`、`%d` 等）与英文源一致；
- 仓库自带语言 `zh` 没有遗漏的可翻译条目；
- 每个 `values-<locale>` 目录都在 `res/xml/locales_config.xml` 中列出，反之亦然。

CI（`.github/workflows/android.yml`）在 Gradle 构建前运行同一脚本。

## Weblate 组件配置

在 Weblate 新建 **Android String Resource** 组件，推荐设置：

| 设置 | 值 |
| --- | --- |
| 文件格式 | Android String Resource |
| 文件掩码（File mask） | `app/src/main/res/values-*/strings*.xml` |
| 单语基础语言文件（Monolingual base language file） | `app/src/main/res/values/strings*.xml` |
| 新翻译的基础文件 | 留空 |
| 源语言 | English |
| 新语言 | 创建新语言文件 |
| 许可证 | 与仓库 `LICENSE` 一致 |
| 仓库分支 | 按实际维护分支填写，建议单独的 `translate` 分支 |

> 如果所用 Weblate 版本不接受基础文件里的通配符，可以按文件名拆成多个组件
> （`strings.xml`、`strings_admin_tools.xml`、`strings_status.xml` 等），
> 它们共享同一个 Weblate 项目和语言，对译者来说仍是同一套界面。

Weblate 会把新翻译写入 `app/src/main/res/values-<locale>/strings*.xml`，并自动推送提交；
合并回主分支即可，无需重新生成任何代码。

## 新增语言时需要同步的列表

Weblate 创建 `values-<locale>/strings*.xml` 后：

1. 在 `app/src/main/res/xml/locales_config.xml` 加入对应 Android
   locale 标签（例如 `de`、`ja`、`pt-BR`），否则 `scripts/check_i18n.py` 会报错，
   Android 13+ 的「应用语言」里也看不到它。
2. 可选：在 `data/AppLanguageManager.kt` 的 `SELECTABLE_LANGUAGES` 和设置页里加入
   该语言，让应用内切换器也能选择；仅跟随系统语言时不需要改代码。
3. 运行 `python3 scripts/check_i18n.py` 并提交。
