---
name: data-analysis
description: 取数落盘后的统计分析。用于对 CSV/DataFrame 计算占比、排名、增长，或做极值、归因、均匀度、趋势、拐点、相关性分析。读取和聚合由模型自己写 pandas/DuckDB，本 skill 只提供 7 种统计洞察算法。
---

# Data Analysis

这个 skill 只封装统计洞察算法，不封装读数、聚合或存储。

## 何时使用

- 已经用 `get_data` 把数据落成 CSV，需要判断“谁最高/最低”“是否集中”“是否平稳”“趋势如何”“拐点在哪”“两个指标是否相关”。
- 已经用 pandas 算出占比、排名或增长，需要对这些结果做一层统计判断。

不要用它替代普通 `groupby`、`pivot_table`、`describe`。占比、排名、增长这些一行 pandas 就能写完。

## 固定开场

每段需要调用洞察的脚本都从这三行开始，不要改写路径写法：

```python
import sys
sys.path.insert(0, "skills/data-analysis/scripts")
from cute_analysis import insight
```

必须写 `skills/data-analysis/` 字面量路径；禁止用 f-string 等方式动态拼接 skill 路径，否则文件不会被推到沙箱。

## 读数据

`get_data` 返回的 `columns[].type` 用于写 `dtype` / `parse_dates`。小结果直接 pandas，上万行用 DuckDB 直接查文件：

```python
import pandas as pd
df = pd.read_csv("sales/channel-30d.csv", parse_dates=["dt"])
```

```python
import duckdb
df = duckdb.sql(
    "SELECT channel, SUM(amount) AS amount FROM 'sales/channel-30d.csv' GROUP BY 1"
).df()
```

`insight` 接收 DataFrame，不要求先聚合；它会按 `breakdown` 自己再聚合一次。

## 调用

```python
result = insight(
    df,
    breakdown="channel",      # 分组/下钻维度，必须存在于 df
    measure="amount",         # 数值指标列，不能有 NaN
    measure_type="quantity",  # quantity=数量，ratio=比率
    analysis_method="OutstandingFirst",
)
```

返回 dict（`model_dump` 去掉原始数据）或 `{"description": "无分析结论"}`。

## 7 种方法

| analysis_method | 回答的问题 | 数据要求 |
| --- | --- | --- |
| `OutstandingFirst` | 哪个分组表现最好、领先多少 | 至少 2 个分组 |
| `OutstandingLast` | 哪个分组表现最差 | 至少 2 个分组 |
| `Attribution` | 第一名是否占据主要贡献 | 指标非负更合理 |
| `Evenness` | 各分组是否均匀、是否集中在少数分组 | 至少 3 个分组 |
| `Trend` | 指标随时间上升/下降/波动 | `breakdown` 必须是时间列 |
| `ChangePoint` | 时间序列在哪个点发生转折 | `breakdown` 必须是时间列 |
| `Correlation` | 两个数值维度是否同向/反向 | `breakdown` 必须是数值列 |

`measure_type`：销售额、订单量、人数这类用 `quantity`；转化率、占比、毛利率这类用 `ratio`。

## 输入契约

- `df` 必须是非空 DataFrame。
- `breakdown` / `measure` 必须是 `df` 的真实列名，不要捏造。
- `measure` 必须数值且无 NaN；有缺失先 `dropna` 或填充。
- `Trend` / `ChangePoint` 的时间列必须能被 `pd.to_datetime` 解析；支持 `YYYY`、`YYYYMM`、`YYYY-MM`、`YYYYMMDD`、`YYYY-MM-DD`。
- `Correlation` 的 `breakdown` 必须是数值列。

输入不满足时 `insight` 抛 `ValueError`，消息会指出缺哪列、哪列为空或哪个方法名不支持。

## 跨轮复用

同一会话短间隔内变量通常还在，但不保证（空闲约 20 分钟、沙箱回收都会丢）。防御式写法：

```python
try:
    df
except NameError:
    df = pd.read_csv("sales/channel-30d.csv", parse_dates=["dt"])
```

如果 `get_data` 用同一个 `outputPath` 覆盖了文件，内存里的旧 `df` 已过期，必须重读。

更多方法的判定细节见 `references/insight-methods.md`。
