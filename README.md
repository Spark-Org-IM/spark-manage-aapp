# spark-manage-aapp

从 **Spark ORG Android 客户端**（`spark-androidapp`）剥离出来的「服务器状态」功能。

**当前状态：仅代码存档，尚未开始开发。** 这里没有 Gradle 工程骨架，
也没有可直接运行的应用——先保存源码、资源和接线说明，开工时再建工程。

## 来源

| 项目 | 值 |
| --- | --- |
| 源仓库 | `https://git.sparkorg.dpdns.org/Spark-Org/spark-androidapp` |
| 源分支 | `dev-261106` |
| 剥离基线提交 | `24f0bfa`（0.0.13 之后的版本） |
| 剥离日期 | 2026-11-17 |
| 主应用移除提交 | `4d1e264` Remove the server status (Komari) feature |

剥离后主应用不再包含服务器状态入口、Komari 数据层、状态账号与状态地址配置。

## 目录

```
app/src/main/java/org/sparkorg/sparkorg/
  data/KomariApi.kt          Komari HTTP 接口（登录、节点、recent、records）
  data/KomariBackend.kt      账号登录后端（AccountBackend 实现）
  data/KomariModels.kt       节点 / 指标 / 规格模型与 JSON 解析
  data/KomariRepository.kt   节点列表与在线状态、内存缓存、登录令牌读取
  data/MetricsHistoryStore.kt 指标历史环形缓冲（合并、持久化）
  ui/status/StatusFragment.kt        节点列表 + 轮询
  ui/status/StatusDetailFragment.kt  节点详情 + 图表 + 快速刷新
  ui/status/NodeAdapter.kt           节点行
  ui/status/StatusFormat.kt          数值格式化
  ui/status/ProgressBarView.kt       自绘进度条
  ui/status/SparkLineView.kt         自绘折线图

app/src/main/res/
  layout/fragment_status.xml
  layout/fragment_status_detail.xml
  layout/item_node.xml
  drawable/ic_status.xml
  drawable/shape_status_dot.xml
  values/strings_status.xml
  values-zh/strings_status.xml
```

## 开工前必读

见 [docs/PORTING.md](docs/PORTING.md)：需要补的依赖、剥离掉的接线点、
建议的新工程结构和第一步任务。

## 许可

与源项目一致（Spark ORG 开源项目）。
